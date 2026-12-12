import { requestEnvelope } from "@/api/client/envelope";
import type { OwnerPage } from "@/api/client/ownerPages";

export interface RepositoryGrant {
  grantId: string;
  tenantId: string;
  workspaceId: string;
  workspaceMembershipId: string;
  memberEmail?: string | null;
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

export async function listOwnerRepositoryGrants(
  tenantId: string, page: number, size: number, signal?: AbortSignal,
): Promise<OwnerPage<RepositoryGrant>> {
  const envelope = await requestEnvelope<OwnerPage<RepositoryGrant>>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/repository-grants`,
    params: { page, size },
    signal,
  });
  return envelope.data;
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
