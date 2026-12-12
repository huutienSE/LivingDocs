package com.livingdocs.mapper;

import com.livingdocs.dto.response.AdminRepositoryConnectionDetailView;
import com.livingdocs.dto.response.AdminRepositoryConnectionListItemView;
import com.livingdocs.dto.response.RepositoryConnectionDetailView;
import com.livingdocs.dto.response.RepositoryConnectionListItemView;
import com.livingdocs.dto.response.RepositoryConnectionListView;
import com.livingdocs.dto.response.RepositoryConnectionView;
import com.livingdocs.dto.response.RepositoryDisconnectionView;
import com.livingdocs.dto.response.RepositoryReauthorizationView;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectResult;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionDetailRecord;
import com.livingdocs.model.RepositoryConnectionDetailResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListRecord;
import com.livingdocs.model.RepositoryConnectionListResult;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.RepositoryDisconnectResult;
import com.livingdocs.model.RepositoryReauthorizeResult;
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
    @Mapping(target = "workspaceId", expression = "java(source.getWorkspaceId())")
    @Mapping(target = "githubConnectionId", expression = "java(source.getGithubConnectionId())")
    @Mapping(target = "externalRepoId", expression = "java(source.getExternalRepoId())")
    @Mapping(target = "repositoryFullName", expression = "java(source.getRepositoryFullName())")
    @Mapping(target = "status", expression = "java(source.getStatus())")
    @Mapping(target = "configRevision", expression = "java(source.getConfigRevision())")
    @Mapping(target = "bindingRevision", expression = "java(source.getBindingRevision())")
    @Mapping(target = "disconnectedAt", expression = "java(source.getDisconnectedAt())")
    @Mapping(target = "reason", expression = "java(source.getReason())")
    @Mapping(target = "updatedAt", expression = "java(source.getUpdatedAt())")
    RepositoryDisconnectionView toDisconnectionView(RepositoryDisconnectResult source);

    @Mapping(target = "repositoryConnectionId", expression = "java(source.getRepositoryConnectionId())")
    @Mapping(target = "workspaceId", expression = "java(source.getWorkspaceId())")
    @Mapping(target = "githubConnectionId", expression = "java(source.getGithubConnectionId())")
    @Mapping(target = "externalRepoId", expression = "java(source.getExternalRepoId())")
    @Mapping(target = "repositoryFullName", expression = "java(source.getRepositoryFullName())")
    @Mapping(target = "defaultBranch", expression = "java(source.getDefaultBranch())")
    @Mapping(target = "status", expression = "java(source.getStatus())")
    @Mapping(target = "configRevision", expression = "java(source.getConfigRevision())")
    @Mapping(target = "bindingRevision", expression = "java(source.getBindingRevision())")
    @Mapping(target = "updatedAt", expression = "java(source.getUpdatedAt())")
    RepositoryReauthorizationView toReauthorizationView(RepositoryReauthorizeResult source);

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

    default RepositoryConnectionDetailView toDetailView(RepositoryConnectionDetailResult result) {
        boolean isAdmin = result.getAccessLevel() == RepositoryConnectionAccessLevel.ADMIN;
        RepositoryConnectionDetailRecord record = result.getRecord();
        boolean validStatus = isAdmin
                ? RepositoryConnectionStatus.isAdminVisible(record.getStatus())
                : RepositoryConnectionStatus.isConsumerUsable(record.getStatus());
        if (!validStatus) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
        }
        if (isAdmin) {
            return new AdminRepositoryConnectionDetailView(
                    record.getRepositoryConnectionId(),
                    record.getWorkspaceId(),
                    record.getGithubConnectionId(),
                    record.getExternalRepoId(),
                    record.getRepositoryFullName(),
                    record.getDefaultBranch(),
                    record.getStatus(),
                    record.getConfigRevision(),
                    record.getDisconnectedAt(),
                    record.getDisconnectReason(),
                    record.getCreatedAt(),
                    record.getUpdatedAt());
        }
        return new RepositoryConnectionDetailView(
                record.getRepositoryConnectionId(),
                record.getWorkspaceId(),
                record.getExternalRepoId(),
                record.getRepositoryFullName(),
                record.getDefaultBranch(),
                record.getStatus(),
                record.getConfigRevision(),
                record.getCreatedAt(),
                record.getUpdatedAt());
    }
}
