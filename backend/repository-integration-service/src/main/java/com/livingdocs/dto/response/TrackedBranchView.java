package com.livingdocs.dto.response;
import java.util.*;
import lombok.Value;
@Value
public class TrackedBranchView {
    UUID repositoryConnectionId;
    String defaultBranch;
    List<String> trackedBranches;
    String configRevision;
    public TrackedBranchView(UUID repositoryConnectionId,String defaultBranch,List<String> trackedBranches,String configRevision) {
        this.repositoryConnectionId=repositoryConnectionId;this.defaultBranch=defaultBranch;
        this.trackedBranches=trackedBranches;this.configRevision=configRevision;
    }
}
