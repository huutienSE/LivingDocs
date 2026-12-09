import { ApiProblemError } from "@/api/client/problem";
import type { QueryClient } from "@tanstack/react-query";

export const queryKeys = {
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
};

export async function invalidateGrantLists(client: QueryClient, tenantId: string, workspaceId: string) {
  await Promise.all([
    client.invalidateQueries({ queryKey: queryKeys.ownerGrants(tenantId) }),
    client.invalidateQueries({ queryKey: queryKeys.workspaceGrants(tenantId, workspaceId) }),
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
    error.code !== "SELF_VERIFICATION_DENIED"
  );
}
