package com.livingdocs.service;

import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import java.util.UUID;

/** Port revalidating GitHub context, discovery pages, App permissions and scoped repository access. */
public interface GitHubRepositoryEvidenceVerifier {
    VerifiedRepositoryEvidence verify(GitHubAuthorizationUser actor, UUID tenantId, UUID workspaceId,
                                      UUID authorizationContextId, String installationId, int installationPage,
                                      String githubRepositoryId, int repositoryPage, String correlationId);
}
