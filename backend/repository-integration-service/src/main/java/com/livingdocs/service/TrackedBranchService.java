package com.livingdocs.service;
import com.livingdocs.model.*;
import java.util.*;
public interface TrackedBranchService {
    TrackedBranchConfiguration read(GitHubAuthorizationUser actor,UUID id,String correlation);
    TrackedBranchConfiguration configure(GitHubAuthorizationUser actor,UUID id,String expected,List<String> refs,String correlation);
}
