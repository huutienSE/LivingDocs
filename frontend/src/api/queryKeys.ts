import { ApiProblemError } from "@/api/client/problem";
import type { QueryClient } from "@tanstack/react-query";

export const queryKeys = {
  platformProvisioning: (identityId: string) => ["platform-provisioning", identityId] as const,
  platformProvisioningPage: (identityId: string, revision: number, status: string, page: number) =>
    ["platform-provisioning", identityId, revision, status, page, 20] as const,
  ownInvitations: ["tenant-invitations", "own"] as const,
  tenantMembers: (tenantId: string) => ["tenants", tenantId, "members"] as const,
  workspaces: (tenantId: string, page?: number, size?: number) =>
    page === undefined
      ? (["tenants", tenantId, "workspaces"] as const)
      : (["tenants", tenantId, "workspaces", page, size] as const),
  workspaceMembers: (tenantId: string, workspaceId: string) =>
    ["tenants", tenantId, "workspaces", workspaceId, "members"] as const,
  workspaceRoles: (tenantId: string, workspaceId: string) =>
    ["tenants", tenantId, "workspaces", workspaceId, "roles"] as const,
  workspaceGrants: (tenantId: string, workspaceId: string) =>
    ["tenants", tenantId, "workspaces", workspaceId, "grants"] as const,
  ownerGrants: (tenantId: string) => ["tenants", tenantId, "owner-grants"] as const,
  ownerInvitations: (tenantId: string) => ["tenants", tenantId, "owner-invitations"] as const,
  documentDetail: (documentId: string) => ["documents", documentId] as const,
  documentVersions: (documentId: string, page?: number, size?: number) =>
    page === undefined
      ? (["documents", documentId, "versions"] as const)
      : (["documents", documentId, "versions", page, size] as const),
  documentSourceLinks: (documentId: string) =>
    ["documents", documentId, "source-links"] as const,
  documentVersion: (versionId: string) => ["document-versions", versionId] as const,
  documentEvidence: (versionId: string, page?: number, size?: number) =>
    page === undefined
      ? (["document-versions", versionId, "evidence"] as const)
      : (["document-versions", versionId, "evidence", page, size] as const),
  analysisJobs: (repositoryId: string, params?: Record<string, unknown>) =>
    params
      ? (["repositories", repositoryId, "analysis-jobs", params] as const)
      : (["repositories", repositoryId, "analysis-jobs"] as const),
  driftIssues: (repositoryId: string, params?: Record<string, unknown>) =>
    params
      ? (["repositories", repositoryId, "drift-issues", params] as const)
      : (["repositories", repositoryId, "drift-issues"] as const),
  driftIssue: (driftIssueId: string) => ["drift-issues", driftIssueId] as const,
  driftEvidence: (driftIssueId: string) => ["drift-issues", driftIssueId, "evidence"] as const,
  analysisJob: (jobId: string) => ["analysis-jobs", jobId] as const,
  analysisJobEvidence: (jobId: string) => ["analysis-jobs", jobId, "evidence"] as const,
  reviewQueue: (filters?: Record<string, unknown>) =>
    filters ? (["review-queue", filters] as const) : (["review-queue"] as const),
  reviewContext: (versionId: string) => ["document-versions", versionId, "review-context"] as const,
  reviewComments: (versionId: string, page?: number, size?: number) =>
    page === undefined
      ? (["document-versions", versionId, "review-comments"] as const)
      : (["document-versions", versionId, "review-comments", page, size] as const),
  reviewHistory: (versionId: string, page?: number, size?: number) =>
    page === undefined
      ? (["document-versions", versionId, "review-history"] as const)
      : (["document-versions", versionId, "review-history", page, size] as const),
  approvalQueue: (page?: number, size?: number) =>
    page === undefined
      ? (["approval-queue"] as const)
      : (["approval-queue", page, size] as const),
  approvalContext: (versionId: string) =>
    ["document-versions", versionId, "approval-context"] as const,
  approvalHistory: (versionId: string, page?: number, size?: number) =>
    page === undefined
      ? (["document-versions", versionId, "approval-history"] as const)
      : (["document-versions", versionId, "approval-history", page, size] as const),
  githubAuthorization: (
    workspaceId: string,
    authorizationContextId?: string,
    installationId?: string,
    installationPage?: number,
  ) =>
    [
      "integrations",
      "github",
      "authorization",
      workspaceId,
      authorizationContextId ?? "",
      installationId ?? "",
      installationPage ?? "",
    ] as const,
  githubInstallations: (contextId: string, page: number) =>
    ["integrations", "github", "contexts", contextId, "installations", page] as const,
  githubRepositories: (contextId: string, installationId: string, page: number) =>
    [
      "integrations",
      "github",
      "contexts",
      contextId,
      "installations",
      installationId,
      "repositories",
      page,
    ] as const,
  workspaceRepositoryConnections: (workspaceId: string) =>
    ["workspaces", workspaceId, "repository-connections"] as const,
  userProfile: (identityId: string) => ["users", "me", identityId] as const,
  tenantDetails: (tenantId: string) => ["tenants", tenantId, "details"] as const,
  workspaceDetails: (workspaceId: string) => ["workspaces", workspaceId, "details"] as const,
  workspaceCollections: (workspaceId: string) => ["workspaces", workspaceId, "collections"] as const,
  workspaceTemplates: (workspaceId: string) => ["workspaces", workspaceId, "templates"] as const,
  workspaceKnowledge: (workspaceId: string, query: string) =>
    ["workspaces", workspaceId, "knowledge", query] as const,
  workspaceLinkedEntities: (workspaceId: string) =>
    ["workspaces", workspaceId, "linked-code-entities"] as const,
  repoTrackedBranches: (repositoryId: string) =>
    ["repositories", repositoryId, "tracked-branches"] as const,
  repoPullRequests: (repositoryId: string) =>
    ["repositories", repositoryId, "pull-requests"] as const,
  repoPullRequestsList: (repositoryId: string, state: string, page = 0, size = 20) =>
    ["repositories", repositoryId, "pull-requests", state, page, size] as const,
  repoPullRequestDetail: (repositoryId: string, prNumber: number, includeFiles = true) =>
    ["repositories", repositoryId, "pull-requests", prNumber, includeFiles] as const,
  repoCommits: (repositoryId: string) =>
    ["repositories", repositoryId, "commits"] as const,
  repoCommitsList: (repositoryId: string, ref: string, page = 0, size = 20) =>
    ["repositories", repositoryId, "commits", ref, page, size] as const,
  repoCommitDetail: (repositoryId: string, sha: string, includeFiles = true) =>
    ["repositories", repositoryId, "commits", "detail", sha, includeFiles] as const,
  repoDriftPolicy: (repositoryId: string) =>
    ["repositories", repositoryId, "drift-policy"] as const,
  repoCodeEntities: (repositoryId: string) =>
    ["repositories", repositoryId, "code-entities"] as const,
  repoDependencies: (repositoryId: string) =>
    ["repositories", repositoryId, "dependencies"] as const,
};

export async function invalidateGrantLists(client: QueryClient, tenantId: string, workspaceId: string) {
  await Promise.all([
    client.invalidateQueries({ queryKey: queryKeys.ownerGrants(tenantId) }),
    client.invalidateQueries({ queryKey: queryKeys.workspaceGrants(tenantId, workspaceId) }),
    client.invalidateQueries({ queryKey: queryKeys.workspaceRepositoryConnections(workspaceId) }),
  ]);
}

/**
 * Returns true when a 403 error indicates changed role/membership permissions
 * that require refreshing AccessContext (excluding self-verification guard).
 */
export function isAuthzErrorRequiringRefresh(error: unknown): boolean {
  return (
    error instanceof ApiProblemError &&
    error.status === 403 &&
    error.code !== "SELF_VERIFICATION_DENIED" &&
    error.code !== "SELF_APPROVAL_FORBIDDEN"
  );
}
