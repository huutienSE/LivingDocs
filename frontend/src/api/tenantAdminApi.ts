import { requestEnvelope } from "@/api/client/envelope";
import type { OwnerPage } from "@/api/client/ownerPages";

export interface TenantInvitation {
  invitationId: string;
  tenantId: string;
  status: string;
  expiresAt: string;
}

export interface OwnerInvitation extends TenantInvitation {
  recipientEmail: string;
  createdAt: string;
}

export async function listOwnerInvitations(
  tenantId: string, page: number, size: number, signal?: AbortSignal,
): Promise<OwnerPage<OwnerInvitation>> {
  const envelope = await requestEnvelope<OwnerPage<OwnerInvitation>>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/invitations`,
    params: { page, size },
    signal,
  });
  return envelope.data;
}

export interface AcceptInvitationResult {
  membershipId: string;
}

export interface TenantMembership {
  membershipId: string;
  tenantId: string;
  identityId: string;
  status: string;
  joinedAt: string;
  email?: string | null;
}

/**
 * Lists active pending organization invitations addressed to the signed-in user.
 */
export async function listOwnInvitations(): Promise<TenantInvitation[]> {
  const envelope = await requestEnvelope<TenantInvitation[]>({
    method: "GET",
    url: "/api/v1/users/me/tenant-invitations",
  });
  return envelope.data;
}

/**
 * Accepts a pending organization invitation and creates an active membership.
 */
export async function acceptInvitation(invitationId: string): Promise<AcceptInvitationResult> {
  const envelope = await requestEnvelope<AcceptInvitationResult>({
    method: "POST",
    url: `/api/v1/users/me/tenant-invitations/${invitationId}/accept`,
  });
  return envelope.data;
}

/**
 * Sends a tenant invitation request by email (returns 202 anti-enumeration receipt).
 */
export async function inviteTenantMember(tenantId: string, email: string): Promise<void> {
  await requestEnvelope<null>({
    method: "POST",
    url: `/api/v1/tenants/${tenantId}/invitations`,
    data: { email },
  });
}

/**
 * Cancels any pending tenant invitation for the given email (returns 202 receipt).
 */
export async function cancelTenantInvitation(tenantId: string, email: string): Promise<void> {
  await requestEnvelope<null>({
    method: "POST",
    url: `/api/v1/tenants/${tenantId}/invitations/cancel`,
    data: { email },
  });
}

/**
 * Lists memberships belonging to the specified organization.
 */
export async function listTenantMembers(tenantId: string): Promise<TenantMembership[]> {
  const envelope = await requestEnvelope<TenantMembership[]>({
    method: "GET",
    url: `/api/v1/tenants/${tenantId}/memberships`,
  });
  return envelope.data;
}

/**
 * Revokes an organization membership (protected against self or last-owner removal).
 */
export async function revokeTenantMember(tenantId: string, membershipId: string): Promise<void> {
  await requestEnvelope<null>({
    method: "DELETE",
    url: `/api/v1/tenants/${tenantId}/memberships/${membershipId}`,
  });
}

export interface TenantDetailsView {
  tenantId: string;
  displayName: string;
  status: string;
}

/**
 * Loads organization settings details (Candidate endpoint; degrades gracefully when inactive).
 */
export async function fetchTenantDetails(
  tenantId: string,
  signal?: AbortSignal,
): Promise<TenantDetailsView> {
  const envelope = await requestEnvelope<TenantDetailsView>({
    method: "GET",
    url: `/api/v1/tenants/${encodeURIComponent(tenantId)}`,
    signal,
  });
  return envelope.data;
}

/**
 * Updates organization display name (Candidate endpoint).
 */
export async function updateTenantDetails(
  tenantId: string,
  displayName: string,
): Promise<TenantDetailsView> {
  const envelope = await requestEnvelope<TenantDetailsView>({
    method: "PATCH",
    url: `/api/v1/tenants/${encodeURIComponent(tenantId)}`,
    data: { displayName },
  });
  return envelope.data;
}
