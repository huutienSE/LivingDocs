package com.livingdocs.mapper;

import com.livingdocs.dto.request.*;
import com.livingdocs.dto.response.*;
import com.livingdocs.model.SourceResolveRequest;
import com.livingdocs.model.SourceResolveResult;
import com.livingdocs.model.SourceValidationRequest;
import com.livingdocs.model.SourceValidationResult;
import com.livingdocs.service.SourceContentService;
import java.util.UUID;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface SourceHttpMapper {
    @Mapping(target = "targetKind", expression = "java(request.getTargetKind().toDomain())")
    SourceContentService.Request toDomain(SourceContentHttpRequest request);

    default SourceResolveRequest toDomain(SourceResolveHttpRequest request) {
        return new SourceResolveRequest(UUID.fromString(request.getRepositoryConnectionId()), request.getTargetKind().toDomain(),
                request.getTargetRef(), request.getExplicitSha());
    }

    default SourceValidationRequest toDomain(SourceValidateHttpRequest request) {
        var event = request.getEventAuthority();
        var authority = event == null ? null : new SourceValidationRequest.EventAuthority(
                event.getBindingRevision(), event.getPolicyRevision(), event.getTargetGeneration(),
                event.getProviderRepositoryId(), event.getSourceRepositoryId(), event.getPrBaseRef(),
                event.getPrBaseSha(), event.getPrMergeBaseSha());
        return new SourceValidationRequest(UUID.fromString(request.getRepositoryConnectionId()), request.getTargetKind().toDomain(),
                request.getTargetRef(), request.getBoundHeadSha(), request.getConfigRevision(), authority);
    }

    @Mapping(target = "tenantId", expression = "java(result.scope().tenantId())")
    @Mapping(target = "workspaceId", expression = "java(result.scope().workspaceId())")
    @Mapping(target = "repositoryConnectionId", expression = "java(result.repositoryConnectionId())")
    @Mapping(target = "targetKind", expression = "java(result.targetKind() == com.livingdocs.model.TargetKind.BRANCH ? com.livingdocs.dto.request.SourceTargetKind.TRACKED_BRANCH : com.livingdocs.dto.request.SourceTargetKind.PR)")
    @Mapping(target = "targetRef", expression = "java(result.targetRef())")
    @Mapping(target = "resolvedSha", expression = "java(result.resolvedSha())")
    @Mapping(target = "configRevision", expression = "java(result.configRevision())")
    @Mapping(target = "sourceRevision", expression = "java(result.sourceRevision())")
    @Mapping(target = "targetGeneration", expression = "java(result.targetGeneration())")
    @Mapping(target = "sourceRepositoryId", expression = "java(result.sourceRepositoryId())")
    @Mapping(target = "baseRef", expression = "java(result.baseRef())")
    @Mapping(target = "baseSha", expression = "java(result.baseSha())")
    @Mapping(target = "targetState", expression = "java(result.targetState())")
    @Mapping(target = "baseRepositoryId", expression = "java(result.baseRepositoryId())")
    @Mapping(target = "headRef", expression = "java(result.headRef())")
    @Mapping(target = "mergeBaseSha", expression = "java(result.mergeBaseSha())")
    @Mapping(target = "snapshotFingerprint", expression = "java(result.snapshotFingerprint())")
    SourceSnapshotView toSnapshot(SourceResolveResult result);

    @Mapping(target = "validationStatus", constant = "PASS")
    @Mapping(target = "reason", constant = "CURRENT")
    @Mapping(target = "validationId", expression = "java(result.validationId())")
    @Mapping(target = "tenantId", expression = "java(result.tenantId())")
    @Mapping(target = "workspaceId", expression = "java(result.workspaceId())")
    @Mapping(target = "repositoryConnectionId", expression = "java(result.repositoryConnectionId())")
    @Mapping(target = "targetKind", expression = "java(result.targetKind() == com.livingdocs.model.TargetKind.BRANCH ? com.livingdocs.dto.request.SourceTargetKind.TRACKED_BRANCH : com.livingdocs.dto.request.SourceTargetKind.PR)")
    @Mapping(target = "targetRef", expression = "java(result.targetRef())")
    @Mapping(target = "validatedHeadSha", expression = "java(result.validatedHeadSha())")
    @Mapping(target = "configRevision", expression = "java(result.configRevision())")
    @Mapping(target = "sourceRevision", expression = "java(result.sourceRevision())")
    @Mapping(target = "checkedAt", expression = "java(result.checkedAt())")
    @Mapping(target = "expiresAt", expression = "java(result.expiresAt())")
    @Mapping(target = "eventAuthorityVerified", ignore = true)
    SourceValidationReceipt toReceipt(SourceValidationResult result);
}
