import { requestEnvelope } from "@/api/client/envelope";

export interface GitHubAppInfo {
  appId: string;
  slug: string;
  name: string;
  installationUrl: string;
}

export interface GitHubRequiredPermission {
  category: string;
  name: string;
  level: string;
  purpose: string;
}

export interface GitHubVerifiedPermission {
  category: string;
  name: string;
  level: string;
}

export type GitHubAuthorizationContextStatus = "NONE" | "PENDING" | "AUTHORIZED";

export type GitHubVerificationStatus =
  | "USER_AUTHORIZATION_REQUIRED"
  | "AUTHORIZATION_PENDING"
  | "INSTALLATION_SELECTION_REQUIRED"
  | "VERIFIED_SUFFICIENT"
  | "VERIFIED_INSUFFICIENT"
  | "INSTALLATION_SUSPENDED";

export interface GitHubInstallationSummary {
  installationId: string;
  accountId: string;
  accountLogin: string;
  repositorySelection: string;
}

export interface GitHubAuthorizationView {
  workspaceId: string;
  integrationType: "GITHUB_APP";
  app: GitHubAppInfo;
  requirementsRevision: string;
  requiredPermissions: GitHubRequiredPermission[];
  requiredEvents: string[];
  context: {
    status: GitHubAuthorizationContextStatus;
    contextId?: string;
    expiresAt?: string;
  };
  verification: {
    status: GitHubVerificationStatus;
    installation?: GitHubInstallationSummary;
    grantedPermissions?: GitHubVerifiedPermission[];
    missingPermissions?: GitHubVerifiedPermission[];
    checkedAt?: string;
    repositoryAccessVerified?: boolean;
  };
}

export interface GitHubAuthorizationContextStartView {
  contextId: string;
  expiresAt: string;
  authorizationUrl: string;
  installationUrl: string;
}

export interface GitHubInstallationItem {
  installationId: string;
  accountId: string;
  accountLogin: string;
  repositorySelection: string;
  suspended: boolean;
}

export interface GitHubInstallationListView {
  items: GitHubInstallationItem[];
  page: number;
  hasNext: boolean;
}

export interface GitHubRepositoryItem {
  repositoryId: string;
  fullName: string;
  canRead: boolean;
}

export interface GitHubRepositoryListView {
  items: GitHubRepositoryItem[];
  page: number;
  hasNext: boolean;
}

export interface ConnectRepositoryPayload {
  authorizationContextId: string;
  installationId: string;
  installationPage: number;
  githubRepositoryId: string;
  repositoryPage: number;
}

export interface RepositoryConnectionView {
  repositoryConnectionId: string;
  workspaceId: string;
  githubConnectionId: string;
  externalRepoId: string;
  repositoryFullName: string;
  defaultBranch: string | null;
  status: string;
  createdAt: string;
  updatedAt: string;
}

export interface ConnectRepositoryResult {
  connection: RepositoryConnectionView;
  reused: boolean;
}

export interface WorkspaceRepositoryConnectionItem {
  repositoryConnectionId: string;
  repositoryFullName: string | null;
  defaultBranch: string | null;
  status: string;
  githubConnectionId?: string;
  externalRepoId?: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface WorkspaceRepositoryConnectionListView {
  items: WorkspaceRepositoryConnectionItem[];
  page: number;
  size: number;
  totalElements: number;
}

export interface SourceDiffFileView {
  path: string;
  previousPath: string | null;
  status: string;
  additions: number;
  deletions: number;
  blobSha: string | null;
  patch: string | null;
  patchTruncated: boolean;
}

export interface PullRequestSummaryView {
  number: number;
  title: string;
  state: string;
  headRef: string;
  headSha: string;
  baseRef: string;
  baseSha: string;
  authorLogin: string | null;
  updatedAt: string | null;
  draft: boolean;
}

export interface PullRequestListView {
  repositoryConnectionId: string;
  state: string;
  page: number;
  size: number;
  hasMore: boolean;
  items: PullRequestSummaryView[];
}

export interface PullRequestDetailView {
  repositoryConnectionId: string;
  number: number;
  title: string;
  state: string;
  headRef: string;
  headSha: string;
  baseRef: string;
  baseSha: string;
  authorLogin: string | null;
  updatedAt: string | null;
  draft: boolean;
  additions: number;
  deletions: number;
  changedFiles: number;
  filesTruncated: boolean;
  files: SourceDiffFileView[];
}

export interface CommitSummaryView {
  sha: string;
  shortSha: string;
  messageHeadline: string;
  authorName: string | null;
  authorLogin: string | null;
  committedAt: string | null;
  parentShas: string[];
}

export interface CommitListView {
  repositoryConnectionId: string;
  ref: string;
  page: number;
  size: number;
  hasMore: boolean;
  items: CommitSummaryView[];
}

export interface CommitDetailView {
  repositoryConnectionId: string;
  sha: string;
  shortSha: string;
  messageHeadline: string;
  authorName: string | null;
  authorLogin: string | null;
  committedAt: string | null;
  parentShas: string[];
  additions: number;
  deletions: number;
  totalFiles: number;
  filesTruncated: boolean;
  files: SourceDiffFileView[];
}

/**
 * Reads GitHub App requirements and transient authorization status for a workspace (API-046).
 */
export async function getGitHubAuthorization(params: {
  workspaceId: string;
  authorizationContextId?: string;
  installationId?: string;
  installationPage?: number;
}): Promise<GitHubAuthorizationView> {
  const query: Record<string, string | number> = { workspaceId: params.workspaceId };
  const contextId = params.authorizationContextId?.trim();
  const installationId = params.installationId?.trim();

  if (contextId) {
    query.authorizationContextId = contextId;
    if (installationId) {
      query.installationId = installationId;
      if (params.installationPage !== undefined) {
        query.installationPage = params.installationPage;
      }
    }
  }

  const envelope = await requestEnvelope<GitHubAuthorizationView>({
    method: "GET",
    url: "/api/v1/integrations/github/authorization",
    params: query,
  });
  return envelope.data;
}

/**
 * Starts an owner-bound GitHub authorization context with browser nonce cookie (LIV-151).
 */
export async function startGitHubAuthorizationContext(
  workspaceId: string,
): Promise<GitHubAuthorizationContextStartView> {
  const envelope = await requestEnvelope<GitHubAuthorizationContextStartView>({
    method: "POST",
    url: "/api/v1/integrations/github/authorization-contexts",
    data: { workspaceId },
    withCredentials: true,
  });
  return envelope.data;
}

/**
 * Lists one 1-based page of GitHub App installations accessible under the context (LIV-151).
 */
export async function listGitHubInstallations(
  contextId: string,
  page = 1,
): Promise<GitHubInstallationListView> {
  const envelope = await requestEnvelope<GitHubInstallationListView>({
    method: "GET",
    url: `/api/v1/integrations/github/authorization-contexts/${contextId}/installations`,
    params: { page },
  });
  return envelope.data;
}

/**
 * Lists one 1-based page of repositories accessible through an installation (LIV-151).
 */
export async function listGitHubRepositories(
  contextId: string,
  installationId: string,
  page = 1,
): Promise<GitHubRepositoryListView> {
  const envelope = await requestEnvelope<GitHubRepositoryListView>({
    method: "GET",
    url: `/api/v1/integrations/github/authorization-contexts/${contextId}/installations/${installationId}/repositories`,
    params: { page },
  });
  return envelope.data;
}

/**
 * Cancels an active GitHub authorization context and clears its browser nonce cookie (LIV-151).
 */
export async function cancelGitHubAuthorizationContext(contextId: string): Promise<void> {
  await requestEnvelope<null>({
    method: "DELETE",
    url: `/api/v1/integrations/github/authorization-contexts/${contextId}`,
    withCredentials: true,
  });
}

/**
 * Connects a verified GitHub repository to the target workspace (API-047).
 */
export async function connectWorkspaceRepository(
  workspaceId: string,
  payload: ConnectRepositoryPayload,
): Promise<ConnectRepositoryResult> {
  const envelope = await requestEnvelope<RepositoryConnectionView>({
    method: "POST",
    url: `/api/v1/workspaces/${workspaceId}/repository-connections`,
    data: payload,
  });
  return {
    connection: envelope.data,
    reused: envelope.code === "REPOSITORY_CONNECTION_REUSED" || envelope.status === 200,
  };
}

/**
 * Lists one 0-based page of repository connections in a workspace (API-048).
 */
export async function listWorkspaceRepositoryConnections(
  workspaceId: string,
  page = 0,
  size = 20,
  signal?: AbortSignal,
): Promise<WorkspaceRepositoryConnectionListView> {
  const envelope = await requestEnvelope<WorkspaceRepositoryConnectionListView>({
    method: "GET",
    url: `/api/v1/workspaces/${workspaceId}/repository-connections`,
    params: { page, size },
    signal,
  });
  return envelope.data;
}

/**
 * Loads all visible repository connections for a workspace across pages (API-048).
 */
export async function listAllWorkspaceRepositoryConnections(
  workspaceId: string,
  signal?: AbortSignal,
): Promise<WorkspaceRepositoryConnectionItem[]> {
  const collected: WorkspaceRepositoryConnectionItem[] = [];
  const pageSize = 100;
  // shortcut: capped at 2000 connections, add server search when API-048 supports filtering
  for (let page = 0; page < 20; page += 1) {
    const res = await listWorkspaceRepositoryConnections(workspaceId, page, pageSize, signal);
    collected.push(...res.items);
    if (res.items.length < pageSize || collected.length >= res.totalElements) {
      break;
    }
  }
  return collected;
}

/**
 * Lists pull requests for a connected workspace repository (API-053).
 */
export async function listRepositoryPullRequests(
  repositoryId: string,
  params: { state?: "open" | "closed" | "all"; page?: number; size?: number } = {},
  signal?: AbortSignal,
): Promise<PullRequestListView> {
  const query: Record<string, string | number> = {};
  if (params.state) {
    query.state = params.state;
  }
  if (params.page !== undefined) {
    query.page = params.page;
  }
  if (params.size !== undefined) {
    query.size = params.size;
  }
  const envelope = await requestEnvelope<PullRequestListView>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/pull-requests`,
    params: Object.keys(query).length > 0 ? query : undefined,
    signal,
  });
  return envelope.data;
}

/**
 * Reads pull request detail and bounded changed file diffs (API-054).
 */
export async function getRepositoryPullRequest(
  repositoryId: string,
  prNumber: number,
  includeFiles = true,
  signal?: AbortSignal,
): Promise<PullRequestDetailView> {
  const envelope = await requestEnvelope<PullRequestDetailView>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/pull-requests/${prNumber}`,
    params: { includeFiles },
    signal,
  });
  return envelope.data;
}

/**
 * Lists commits for a tracked branch or ref on a connected repository (API-055).
 */
export async function listRepositoryCommits(
  repositoryId: string,
  params: { ref?: string; page?: number; size?: number } = {},
  signal?: AbortSignal,
): Promise<CommitListView> {
  const query: Record<string, string | number> = {};
  if (params.ref && params.ref.trim()) {
    query.ref = params.ref.trim();
  }
  if (params.page !== undefined) {
    query.page = params.page;
  }
  if (params.size !== undefined) {
    query.size = params.size;
  }
  const envelope = await requestEnvelope<CommitListView>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/commits`,
    params: Object.keys(query).length > 0 ? query : undefined,
    signal,
  });
  return envelope.data;
}

/**
 * Reads single commit detail and bounded changed file diffs via ?sha= (API-055).
 */
export async function getRepositoryCommit(
  repositoryId: string,
  sha: string,
  includeFiles = true,
  signal?: AbortSignal,
): Promise<CommitDetailView> {
  const envelope = await requestEnvelope<CommitDetailView>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/commits`,
    params: { sha, includeFiles },
    signal,
  });
  return envelope.data;
}
