package com.livingdocs.mapper;

import com.livingdocs.dto.response.RepositoryConnectionView;
import com.livingdocs.model.RepositoryConnectResult;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** Maps verified repository connection domain result to the public wire DTO. */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface RepositoryConnectionMapper {

    @Mapping(target = "repositoryConnectionId", expression = "java(source.getRepositoryConnectionId())")
    @Mapping(target = "workspaceId", expression = "java(source.getWorkspaceId())")
    @Mapping(target = "githubConnectionId", expression = "java(source.getGithubConnectionId())")
    @Mapping(target = "externalRepoId", expression = "java(source.getExternalRepoId())")
    @Mapping(target = "repositoryFullName", expression = "java(source.getRepositoryFullName())")
    @Mapping(target = "defaultBranch", expression = "java(source.getDefaultBranch())")
    @Mapping(target = "status", expression = "java(source.getStatus())")
    @Mapping(target = "createdAt", expression = "java(source.getCreatedAt())")
    @Mapping(target = "updatedAt", expression = "java(source.getUpdatedAt())")
    RepositoryConnectionView toView(RepositoryConnectResult source);
}
