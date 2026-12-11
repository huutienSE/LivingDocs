package com.livingdocs.model;
import java.util.*;
public record TrackedBranchConfiguration(UUID repositoryConnectionId,String defaultBranch,List<String> trackedBranches,String configRevision) {}
