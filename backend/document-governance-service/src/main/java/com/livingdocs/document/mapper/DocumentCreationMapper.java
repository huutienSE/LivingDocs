package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.DocumentCreatedResponse;
import com.livingdocs.document.entity.DocumentEntity;
import java.util.UUID;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** Maps persisted canonical documents to API-100 response DTOs. */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface DocumentCreationMapper {
    @Mapping(target = "documentId", source = "document.id")
    @Mapping(target = "workspaceId", source = "workspaceId")
    @Mapping(target = "collectionId", source = "document.collectionId")
    @Mapping(target = "repositoryConnectionId", source = "document.repositoryConnectionId")
    @Mapping(target = "title", source = "document.title")
    @Mapping(target = "ownershipRef", source = "document.ownershipRef")
    @Mapping(target = "status", source = "document.status")
    DocumentCreatedResponse toResponse(DocumentEntity document, UUID workspaceId);
}
