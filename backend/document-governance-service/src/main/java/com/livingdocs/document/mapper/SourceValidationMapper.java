package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.request.SourceValidationRequest;
import com.livingdocs.document.dto.response.SourceValidationReceipt;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.SourceReviewValidation;
import org.mapstruct.*;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface SourceValidationMapper {
    @Mapping(target = "targetKind", source = "sourceTargetKind")
    @Mapping(target = "targetRef", source = "sourceTargetRef")
    @Mapping(target = "boundHeadSha", source = "sourceSha")
    @Mapping(target = "configRevision", source = "sourceConfigRevision")
    SourceValidationRequest toRequest(DocumentVersion version);

    @Mapping(target = "validationId", expression = "java(receipt.getValidationId().toString())")
    @Mapping(target = "tenantId", source = "receipt.tenantId")
    @Mapping(target = "workspaceId", source = "receipt.workspaceId")
    @Mapping(target = "repositoryConnectionId", source = "receipt.repositoryConnectionId")
    @Mapping(target = "versionId", source = "version.id")
    @Mapping(target = "versionRevision", source = "version.revision")
    SourceReviewValidation toValidation(SourceValidationReceipt receipt, DocumentVersion version);
}
