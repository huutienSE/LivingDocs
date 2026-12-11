import { requestEnvelope } from "@/api/client/envelope";
import { ApiProblemError } from "@/api/client/problem";
import { readSessionCsrf } from "@/auth/session";

export interface RegisterPayload {
  email: string;
  password: string;
}

export interface RegisterResult {
  identityId: string;
}

export interface LoginPayload {
  email: string;
  password: string;
}

export interface LoginResult {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
}

export interface RepositoryGrantStatus {
  grantId: string;
  repositoryConnectionId: string;
  status: string;
  verificationStatus: string;
  effective: boolean;
  effectiveReason: string | null;
}

export interface WorkspaceGrant {
  workspaceId: string;
  workspaceName?: string;
  workspaceMembershipId?: string;
  roles: string[];
  permissions: string[];
  repositoryIds: string[];
  repositoryGrantStatuses: RepositoryGrantStatus[];
}

export interface AccessContext {
  identityId: string;
  email?: string;
  tenantId: string | null;
  tenantName?: string | null;
  authzRevision: number;
  evaluatedAt: string;
  tenantRoles: string[];
  tenantPermissions: string[];
  workspaceGrants: WorkspaceGrant[];
  platformAuthority?: { roles: string[]; permissions: string[]; authzRevision: number } | null;
}

/**
 * Registers a local identity without assigning a tenant or role.
 */
export async function registerIdentity(payload: RegisterPayload): Promise<RegisterResult> {
  const envelope = await requestEnvelope<RegisterResult>({
    method: "POST",
    url: "/api/v1/auth/register",
    data: payload,
    skipAuth: true,
  });
  return envelope.data;
}

/**
 * Authenticates credentials and returns an Access JWT payload.
 */
export async function loginWithPassword(payload: LoginPayload): Promise<LoginResult> {
  const envelope = await requestEnvelope<LoginResult>({
    method: "POST",
    url: "/api/v1/auth/login",
    data: payload,
    skipAuth: true,
    withCredentials: true,
  });
  return envelope.data;
}

async function requestBrowserSession<T>(action: "refresh" | "logout") {
  const csrf = readSessionCsrf();
  if (!csrf) throw new ApiProblemError({ status: 401, code: "SESSION_INVALID" });
  return requestEnvelope<T>({
    method: "POST",
    url: `/api/v1/auth/${action}`,
    headers: { "X-CSRF-Token": csrf },
    withCredentials: true,
    skipAuth: true,
  });
}

export async function refreshBrowserSession(): Promise<string> {
  return (await requestBrowserSession<LoginResult>("refresh")).data.accessToken;
}

export async function logoutBrowserSession(): Promise<void> {
  await requestBrowserSession<void>("logout");
}

/**
 * Loads the current identity's tenant, roles, and workspace grant snapshot.
 */
export async function fetchAccessContext(alreadyRefreshed = false): Promise<AccessContext> {
  const envelope = await requestEnvelope<AccessContext>({
    method: "GET",
    url: "/api/v1/users/me/access-context",
    ...(alreadyRefreshed ? { _retriedAfterRefresh: true } : {}),
  });
  return envelope.data;
}

const ROLE_LABELS: Record<string, string> = {
  TENANT_OWNER: "Owner",
  TECHNICAL_LEAD: "Technical Lead",
  DEVELOPER: "Developer",
  STAFF: "Staff",
  MANAGER: "Manager",
};

const PERMISSION_LABELS: Record<string, string> = {
  TENANT_ADMIN: "Organization Admin",
  WORKSPACE_VIEW: "Workspace View",
  DOCUMENT_READ: "Read Docs",
  DOCUMENT_AUTHOR: "Author Docs",
  DOCUMENT_STAFF_REVIEW: "Staff Review",
  DOCUMENT_FINAL_APPROVE: "Final Approval",
  DOCUMENT_PUBLISH: "Publish Docs",
  REPOSITORY_CONNECT: "Connect Repos",
};

/**
 * Formats an authorization role identifier into a concise human-readable label.
 */
export function formatRoleLabel(role: string): string {
  return ROLE_LABELS[role] ?? role.replace(/_/g, " ").toLowerCase();
}

/**
 * Formats an authorization permission identifier into a concise human-readable label.
 */
export function formatPermissionLabel(permission: string): string {
  return PERMISSION_LABELS[permission] ?? permission.replace(/_/g, " ").toLowerCase();
}

/**
 * Translates repository grant status reasons into plain English without exposing raw enum keys.
 */
export function formatGrantReason(
  status: string,
  verificationStatus: string,
  effective: boolean,
  effectiveReason: string | null,
): string {
  if (effective) {
    return "Ready for authoring and review";
  }
  if (status === "REVOKED") {
    return "Access has been revoked";
  }
  if (verificationStatus === "PENDING" || effectiveReason?.includes("VERIFIED")) {
    return "Waiting for owner verification";
  }
  if (effectiveReason?.includes("CONNECTION")) {
    return "Linked repository is inactive";
  }
  return "Repository access is currently inactive";
}

export async function startGitHubOAuth(): Promise<{ authorizationUrl: string; expiresIn: number }> {
  return (await requestEnvelope<{ authorizationUrl: string; expiresIn: number }>({
    method: "GET", url: "/api/v1/auth/github/start", skipAuth: true, withCredentials: true,
  })).data;
}

export async function startGoogleOAuth(): Promise<{ authorizationUrl: string; expiresIn: number }> {
  return (await requestEnvelope<{ authorizationUrl: string; expiresIn: number }>({
    method: "GET", url: "/api/v1/auth/google/start", skipAuth: true, withCredentials: true,
  })).data;
}

export async function completeOAuthLogin(): Promise<LoginResult> {
  const csrf = document.cookie.split(";").map(value => value.trim())
    .find(value => value.startsWith("ld_oauth_csrf="))?.slice("ld_oauth_csrf=".length);
  if (!csrf) throw new ApiProblemError({ status: 400, code: "OAUTH_REQUEST_INVALID" });
  const envelope = await requestEnvelope<LoginResult>({
    method: "POST", url: "/api/v1/auth/oauth/complete", skipAuth: true,
    withCredentials: true, headers: { "X-OAuth-CSRF": csrf },
  });
  const result = envelope.data;
  if (envelope.code !== "LOGIN_SUCCEEDED" || typeof result?.accessToken !== "string"
      || !result.accessToken || result.tokenType !== "Bearer"
      || !Number.isInteger(result.expiresIn) || result.expiresIn <= 0) {
    throw new ApiProblemError({ status: 502, code: "OAUTH_RESPONSE_INVALID" });
  }
  return result;
}
