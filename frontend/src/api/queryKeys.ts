import { ApiProblemError } from "@/api/client/problem";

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
  documentDetail: (documentId: string) => ["documents", documentId] as const,
  documentVersions: (documentId: string, page?: number, size?: number) =>
    page === undefined
      ? (["documents", documentId, "versions"] as const)
      : (["documents", documentId, "versions", page, size] as const),
  documentVersion: (versionId: string) => ["document-versions", versionId] as const,
  documentEvidence: (versionId: string, page?: number, size?: number) =>
    page === undefined
      ? (["document-versions", versionId, "evidence"] as const)
      : (["document-versions", versionId, "evidence", page, size] as const),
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
};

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
