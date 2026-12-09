package com.livingdocs.mapper;

import com.livingdocs.dto.response.AdminRepositoryConnectionListItemView;
import com.livingdocs.dto.response.RepositoryConnectionListItemView;
import com.livingdocs.dto.response.RepositoryConnectionListView;
import com.livingdocs.dto.response.RepositoryConnectionView;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListRecord;
import com.livingdocs.model.RepositoryConnectionListResult;
import com.livingdocs.model.RepositoryConnectionStatus;
import java.util.List;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

/** Maps verified repository connection domain results to public wire DTOs (D02 projection). */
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

    @Mapping(target = "repositoryConnectionId", expression = "java(source.getRepositoryConnectionId())")
    @Mapping(target = "repositoryFullName", expression = "java(source.getRepositoryFullName())")
    @Mapping(target = "defaultBranch", expression = "java(source.getDefaultBranch())")
    @Mapping(target = "status", expression = "java(source.getStatus())")
    RepositoryConnectionListItemView toConsumerItem(RepositoryConnectionListRecord source);

    @Mapping(target = "repositoryConnectionId", expression = "java(source.getRepositoryConnectionId())")
    @Mapping(target = "repositoryFullName", expression = "java(source.getRepositoryFullName())")
    @Mapping(target = "defaultBranch", expression = "java(source.getDefaultBranch())")
    @Mapping(target = "status", expression = "java(source.getStatus())")
    @Mapping(target = "githubConnectionId", expression = "java(source.getGithubConnectionId())")
    @Mapping(target = "externalRepoId", expression = "java(source.getExternalRepoId())")
    @Mapping(target = "createdAt", expression = "java(source.getCreatedAt())")
    @Mapping(target = "updatedAt", expression = "java(source.getUpdatedAt())")
    AdminRepositoryConnectionListItemView toAdminItem(RepositoryConnectionListRecord source);

    default RepositoryConnectionListView toListView(RepositoryConnectionListResult result) {
        boolean isAdmin = result.getAccessLevel() == RepositoryConnectionAccessLevel.ADMIN;
        List<RepositoryConnectionListItemView> items = result.getItems().stream()
                .map(record -> {
                    boolean validStatus = isAdmin
                            ? RepositoryConnectionStatus.isAdminVisible(record.getStatus())
                            : RepositoryConnectionStatus.isConsumerUsable(record.getStatus());
                    if (!validStatus) {
                        throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
                    }
                    return isAdmin ? (RepositoryConnectionListItemView) toAdminItem(record) : toConsumerItem(record);
                })
                .toList();
        return new RepositoryConnectionListView(items, result.getPage(), result.getSize(), result.getTotalElements());
    }
}
