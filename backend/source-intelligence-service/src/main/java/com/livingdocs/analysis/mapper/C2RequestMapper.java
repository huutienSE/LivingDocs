package com.livingdocs.analysis.mapper;

import com.livingdocs.analysis.client.C2HttpModels.*;
import com.livingdocs.analysis.model.C2Models.Target;
import java.util.List;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** Maps service-local models to the authority-owned wire contracts. */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface C2RequestMapper {
    @Mapping(target = "explicitSha", source = "expectedHeadSha")
    ResolveRequest resolve(Target target);

    @Mapping(target = "repositoryConnectionId", source = "target.repositoryConnectionId")
    @Mapping(target = "targetKind", source = "target.targetKind")
    @Mapping(target = "targetRef", source = "target.targetRef")
    @Mapping(target = "eventAuthority", ignore = true)
    ValidateRequest validate(Target target, String boundHeadSha, String configRevision);

    @Mapping(target = "baseSha", expression = "java(\"PR\".equals(target.getTargetKind()) ? snapshot.getBaseSha() : target.getBranchBaseSha())")
    @Mapping(target = "headSha", source = "snapshot.resolvedSha")
    @Mapping(target = "repositoryConnectionId", source = "target.repositoryConnectionId")
    @Mapping(target = "targetKind", source = "target.targetKind")
    @Mapping(target = "targetRef", source = "target.targetRef")
    @Mapping(target = "size", constant = "100")
    @Mapping(target = "beforePath", ignore = true)
    @Mapping(target = "afterPath", ignore = true)
    @Mapping(target = "beforeBlobSha", ignore = true)
    @Mapping(target = "afterBlobSha", ignore = true)
    ContentRequest content(Target target, Snapshot snapshot, String mode, int page);

    @Mapping(target = "size", constant = "100")
    MappingRequest mapping(Target target, List<String> changedPaths, int page);

    @Mapping(target = "method", constant = "POST")
    TokenRequest token(Target target, String audience, String operation, String path);
}
