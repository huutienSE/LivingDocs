import * as React from "react";
import { useQuery } from "@tanstack/react-query";
import { collectOwnerPages } from "@/api/client/ownerPages";
import { queryKeys } from "@/api/queryKeys";
import { listOwnerRepositoryGrants, type RepositoryGrant } from "@/api/repositoryGrantApi";
import { listWorkspaces, type WorkspaceSummary } from "@/api/workspaceAdminApi";

export interface EnrichedRepositoryGrant extends RepositoryGrant {
  workspaceName: string;
}

export interface OrganizationGrantsResult {
  workspaces: WorkspaceSummary[];
  grants: EnrichedRepositoryGrant[];
  pendingCount: number;
  incomplete: boolean;
  isLoading: boolean;
  isFetching: boolean;
  error: unknown;
  refetchAll: () => Promise<void>;
}

const EMPTY_WORKSPACES: WorkspaceSummary[] = [];

export function useOrganizationGrants(tenantId: string): OrganizationGrantsResult {
  const workspacesQuery = useQuery({
    queryKey: queryKeys.workspaces(tenantId, 0, 100),
    queryFn: () => listWorkspaces(tenantId, 0, 100),
    enabled: Boolean(tenantId),
  });

  const workspaces = workspacesQuery.data?.items ?? EMPTY_WORKSPACES;

  const grantsQuery = useQuery({
    queryKey: queryKeys.ownerGrants(tenantId),
    queryFn: ({ signal }) => collectOwnerPages(
      (page, size) => listOwnerRepositoryGrants(tenantId, page, size, signal),
      (grant) => grant.grantId,
    ),
    enabled: Boolean(tenantId),
  });

  const grants = React.useMemo<EnrichedRepositoryGrant[]>(() => {
    const names = new Map(workspaces.map((workspace) => [workspace.workspaceId, workspace.name]));
    return (grantsQuery.data?.items ?? []).map((grant) => ({
      ...grant,
      workspaceName: names.get(grant.workspaceId) ?? `Workspace ${grant.workspaceId.slice(0, 8)}`,
    }));
  }, [workspaces, grantsQuery.data]);

  const pendingCount = React.useMemo(
    () =>
      grants.filter(
        (grant) => grant.status === "ACTIVE" && grant.verificationStatus === "PENDING",
      ).length,
    [grants],
  );

  const refetchAll = React.useCallback(async () => {
    await Promise.all([workspacesQuery.refetch(), grantsQuery.refetch()]);
  }, [workspacesQuery.refetch, grantsQuery.refetch]);

  return {
    workspaces,
    grants,
    pendingCount,
    incomplete: grantsQuery.data?.incomplete ?? false,
    isLoading: workspacesQuery.isLoading || grantsQuery.isLoading,
    isFetching: workspacesQuery.isFetching || grantsQuery.isFetching,
    error: grantsQuery.error ?? workspacesQuery.error,
    refetchAll,
  };
}
