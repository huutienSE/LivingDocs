import { requestEnvelope } from "@/api/client/envelope";

export interface RepositoryGrant {
  grantId: string;
  tenantId: string;
  workspaceId: string;
  workspaceMembershipId: string;
  repositoryConnectionId: string;
  status: string;
  verificationStatus: string;
  verificationSource: string | null;
  effectiveReason: string | null;
  effective: boolean;
  verifiedBindingRevision: number | null;
  verifiedAt: string | null;
  endedAt: string | null;
  operatorIdentityId?: string | null;
  provenance?: string | null;
}

export interface RequestRepositoryGrantPayload {
  workspaceMembershipId: string;
  repositoryConnectionId: string;
  provenance: string;
}

/**
 * Lists repository access grants scoped to a workspace (all for owner, own for recipient).
 */
export async function listRepositoryGrants(
  tenantId: string,
  workspaceId: string,
): Promise<RepositoryGrant[]> {
  const envelope = await requestEnvelope<RepositoryGrant[]>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/repository-grants`,
  });
  return envelope.data;
}

/**
 * Fetches a single repository access grant by ID.
 */
export async function getRepositoryGrant(
  tenantId: string,
  workspaceId: string,
  grantId: string,
): Promise<RepositoryGrant> {
  const envelope = await requestEnvelope<RepositoryGrant>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/repository-grants/${grantId}`,
  });
  return envelope.data;
}

/**
 * Submits a PENDING repository access grant request using an Idempotency-Key UUID.
 */
export async function requestRepositoryGrant(
  tenantId: string,
  workspaceId: string,
  payload: RequestRepositoryGrantPayload,
  idempotencyKey: string,
): Promise<RepositoryGrant> {
  const envelope = await requestEnvelope<RepositoryGrant>({
    method: "POST",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/repository-grants`,
    data: payload,
    idempotencyKey,
  });
  return envelope.data;
}

/**
 * Verifies a pending repository access grant (enforces actor != requester on server).
 */
export async function verifyRepositoryGrant(
  tenantId: string,
  workspaceId: string,
  grantId: string,
): Promise<RepositoryGrant> {
  const envelope = await requestEnvelope<RepositoryGrant>({
    method: "POST",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/repository-grants/${grantId}/verify`,
  });
  return envelope.data;
}

/**
 * Revokes an active repository access grant (idempotent for owner or active recipient).
 */
export async function revokeRepositoryGrant(
  tenantId: string,
  workspaceId: string,
  grantId: string,
): Promise<RepositoryGrant> {
  const envelope = await requestEnvelope<RepositoryGrant>({
    method: "POST",
    url: `/api/v1/tenants/${tenantId}/workspaces/${workspaceId}/repository-grants/${grantId}/revoke`,
  });
  return envelope.data;
}
