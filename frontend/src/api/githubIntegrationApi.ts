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
