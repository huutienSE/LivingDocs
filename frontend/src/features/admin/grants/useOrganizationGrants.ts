import * as React from "react";
import { useQueries, useQuery } from "@tanstack/react-query";
import { queryKeys } from "@/api/queryKeys";
import { listRepositoryGrants, type RepositoryGrant } from "@/api/repositoryGrantApi";
import { listWorkspaces, type WorkspaceSummary } from "@/api/workspaceAdminApi";

export interface EnrichedRepositoryGrant extends RepositoryGrant {
  workspaceName: string;
}

export interface OrganizationGrantsResult {
  workspaces: WorkspaceSummary[];
  grants: EnrichedRepositoryGrant[];
  pendingCount: number;
  isLoading: boolean;
  isFetching: boolean;
  error: unknown;
  refetchAll: () => Promise<void>;
}

const EMPTY_WORKSPACES: WorkspaceSummary[] = [];

/**
 * Aggregates repository access grants across all active workspaces in the organization.
 * Encapsulated in one hook so a future tenant-wide backend list endpoint can swap in cleanly.
 */
export function useOrganizationGrants(tenantId: string): OrganizationGrantsResult {
  const workspacesQuery = useQuery({
    queryKey: queryKeys.workspaces(tenantId, 0, 100),
    queryFn: () => listWorkspaces(tenantId, 0, 100),
    enabled: Boolean(tenantId),
  });

  const workspaces = workspacesQuery.data?.items ?? EMPTY_WORKSPACES;

  const grantQueries = useQueries({
    queries: workspaces.map((workspace) => ({
      queryKey: queryKeys.workspaceGrants(tenantId, workspace.workspaceId),
      queryFn: () => listRepositoryGrants(tenantId, workspace.workspaceId),
      enabled: Boolean(tenantId),
    })),
  });

  const grants = React.useMemo<EnrichedRepositoryGrant[]>(() => {
    const combined: EnrichedRepositoryGrant[] = [];
    workspaces.forEach((workspace, index) => {
      const items = grantQueries[index]?.data ?? [];
      for (const item of items) {
        combined.push({
          ...item,
          workspaceName: workspace.name,
        });
      }
    });
    return combined;
  }, [workspaces, grantQueries]);

  const pendingCount = React.useMemo(
    () =>
      grants.filter(
        (grant) => grant.status === "ACTIVE" && grant.verificationStatus === "PENDING",
      ).length,
    [grants],
  );

  const isLoading =
    workspacesQuery.isLoading ||
    (workspaces.length > 0 && grantQueries.some((query) => query.isLoading));
  const isFetching =
    workspacesQuery.isFetching || grantQueries.some((query) => query.isFetching);
  const firstGrantError = grantQueries.find((query) => query.isError)?.error;
  const error = workspacesQuery.error ?? firstGrantError ?? null;

  const refetchAll = React.useCallback(async () => {
    const wsResult = await workspacesQuery.refetch();
    if (wsResult.data?.items.length) {
      await Promise.all(grantQueries.map((query) => query.refetch()));
    }
  }, [workspacesQuery, grantQueries]);

  return {
    workspaces,
    grants,
    pendingCount,
    isLoading,
    isFetching,
    error,
    refetchAll,
  };
}
