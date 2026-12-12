import { requestEnvelope } from "@/api/client/envelope";

export interface WorkspaceSummary {
  workspaceId: string;
  tenantId: string;
  name: string;
  status: string;
  createdAt: string;
}

export interface WorkspacePage {
  items: WorkspaceSummary[];
  page: number;
  size: number;
  totalElements: number;
}

export interface WorkspaceMembership {
  workspaceMembershipId: string;
  tenantId: string;
  workspaceId: string;
  tenantMembershipId: string;
  identityId: string;
  status: string;
  roleCodes: string[];
  roleSetVersion: number;
  email?: string | null;
}

/**
 * Lists active workspaces in the organization with pagination.
 */
export async function listWorkspaces(
  tenantId: string,
  page = 0,
  size = 20,
): Promise<WorkspacePage> {
  const envelope = await requestEnvelope<WorkspacePage>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/workspaces`,
    params: { page, size },
  });
  return envelope.data;
}

/**
 * Creates a new workspace using an Idempotency-Key UUID header.
 */
export async function createWorkspace(
  tenantId: string,
  name: string,
  idempotencyKey: string,
): Promise<WorkspaceSummary> {
  const envelope = await requestEnvelope<WorkspaceSummary>({
    method: "POST",
    url: `/api/v1/tenants/${tenantId}/workspaces`,
    data: { name },
    idempotencyKey,
  });
  return envelope.data;
}

/**
 * Lists effective memberships and assigned role sets within a workspace.
 */
export async function listWorkspaceMembers(
  tenantId: string,
  workspaceId: string,
): Promise<WorkspaceMembership[]> {
  const envelope = await requestEnvelope<WorkspaceMembership[]>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/memberships`,
  });
  return envelope.data;
}

/**
 * Adds an existing organization member to a workspace by tenantMembershipId.
 */
export async function addWorkspaceMember(
  tenantId: string,
  workspaceId: string,
  tenantMembershipId: string,
): Promise<WorkspaceMembership> {
  const envelope = await requestEnvelope<WorkspaceMembership>({
    method: "POST",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/memberships`,
    data: { tenantMembershipId },
  });
  return envelope.data;
}

/**
 * Revokes a workspace membership without removing the user's organization membership.
 */
export async function revokeWorkspaceMember(
  tenantId: string,
  workspaceId: string,
  membershipId: string,
): Promise<void> {
  await requestEnvelope<null>({
    method: "DELETE",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/memberships/${membershipId}`,
  });
}

/**
 * Loads the available workspace-scoped role codes.
 */
export async function fetchWorkspaceRoleCatalog(
  tenantId: string,
  workspaceId: string,
): Promise<string[]> {
  const envelope = await requestEnvelope<string[]>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/roles`,
  });
  return envelope.data;
}

/**
 * Replaces a workspace member's role set using quoted integer optimistic concurrency control.
 */
export async function replaceWorkspaceRoles(
  tenantId: string,
  workspaceId: string,
  membershipId: string,
  roleCodes: string[],
  roleSetVersion: number,
): Promise<WorkspaceMembership> {
  const envelope = await requestEnvelope<WorkspaceMembership>({
    method: "PUT",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/memberships/${membershipId}/roles`,
    data: { roleCodes },
    ifMatch: `"${roleSetVersion}"`,
  });
  return envelope.data;
}

export interface WorkspaceDetailsView {
  workspaceId: string;
  tenantId: string;
  name: string;
  status: "ACTIVE" | "ARCHIVED";
  createdAt: string;
}

/**
 * Reads workspace settings details (Candidate endpoint; degrades gracefully when inactive).
 */
export async function fetchWorkspaceDetails(
  workspaceId: string,
  signal?: AbortSignal,
): Promise<WorkspaceDetailsView> {
  const envelope = await requestEnvelope<WorkspaceDetailsView>({
    method: "GET",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}`,
    signal,
  });
  return envelope.data;
}

/**
 * Updates workspace name or status (Candidate endpoint).
 */
export async function updateWorkspaceDetails(
  workspaceId: string,
  patch: { name?: string; status?: "ACTIVE" | "ARCHIVED" },
): Promise<WorkspaceDetailsView> {
  const envelope = await requestEnvelope<WorkspaceDetailsView>({
    method: "PATCH",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}`,
    data: patch,
  });
  return envelope.data;
}
