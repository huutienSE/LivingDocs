import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Plus, RefreshCw } from "lucide-react";
import { useParams } from "react-router-dom";
import { formatGrantReason } from "@/api/authApi";
import { describeError } from "@/api/client/problem";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import {
  listRepositoryGrants,
  revokeRepositoryGrant,
  type RepositoryGrant,
} from "@/api/repositoryGrantApi";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/dialog";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { RequestGrantDialog } from "@/features/grants/RequestGrantDialog";
import { shortId, statusTone } from "@/lib/format";

/**
 * Workspace Repositories view for tracking repository grant verification and submitting new requests.
 */
export function WorkspaceRepositoriesPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const tenantId = accessContext?.tenantId ?? "";

  const [requestOpen, setRequestOpen] = React.useState(false);
  const [grantToRevoke, setGrantToRevoke] = React.useState<RepositoryGrant | null>(null);
  const [actionAlert, setActionAlert] = React.useState<{
    variant: "success" | "danger";
    message: string;
  } | null>(null);

  const grantsQuery = useQuery({
    queryKey: queryKeys.workspaceGrants(tenantId, workspaceId),
    queryFn: () => listRepositoryGrants(tenantId, workspaceId),
    enabled: Boolean(tenantId && workspaceId),
  });

  const revokeMutation = useMutation({
    mutationFn: (grant: RepositoryGrant) =>
      revokeRepositoryGrant(tenantId, workspaceId, grant.grantId),
    onMutate: () => {
      setActionAlert(null);
    },
    onSuccess: async () => {
      setGrantToRevoke(null);
      await Promise.all([
        queryClient.invalidateQueries({
          queryKey: queryKeys.workspaceGrants(tenantId, workspaceId),
        }),
        refreshAccessContext(),
      ]);
      setActionAlert({
        variant: "success",
        message: "Repository access grant revoked.",
      });
    },
    onError: async (error) => {
      setGrantToRevoke(null);
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
      await queryClient.invalidateQueries({
        queryKey: queryKeys.workspaceGrants(tenantId, workspaceId),
      });
      setActionAlert({
        variant: "danger",
        message: describeError(error),
      });
    },
  });

  if (!accessContext || !tenantId || !workspaceId) {
    return null;
  }

  const workspaceGrant = accessContext.workspaceGrants.find(
    (item) => item.workspaceId === workspaceId,
  );
  const isTenantOwner = accessContext.tenantRoles.includes("TENANT_OWNER");
  const isTechnicalLead = Boolean(workspaceGrant?.roles.includes("TECHNICAL_LEAD"));
  const canRequestGrant = isTenantOwner || isTechnicalLead;

  const grants = grantsQuery.data ?? [];
  const inferredWorkspaceMembershipId = grants[0]?.workspaceMembershipId ?? null;

  return (
    <div>
      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Repositories
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            View repository access status and request verification for this workspace.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Button
            size="sm"
            onClick={() => void grantsQuery.refetch()}
            disabled={grantsQuery.isFetching}
          >
            <RefreshCw
              className={grantsQuery.isFetching ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
              aria-hidden="true"
            />
            Refresh
          </Button>
          {canRequestGrant ? (
            <Button variant="primary" size="sm" onClick={() => setRequestOpen(true)}>
              <Plus className="h-3.5 w-3.5" aria-hidden="true" />
              Request Access
            </Button>
          ) : null}
        </div>
      </div>

      {!canRequestGrant ? (
        <Alert variant="info" className="mb-4">
          Repository access requests can be submitted by a Technical Lead or Organization Owner.
        </Alert>
      ) : null}

      {actionAlert ? (
        <Alert variant={actionAlert.variant} className="mb-4">
          {actionAlert.message}
        </Alert>
      ) : null}

      {grantsQuery.isLoading ? (
        <LoadingState label="Loading repository access..." />
      ) : grantsQuery.isError ? (
        <ErrorState
          message={describeError(grantsQuery.error)}
          onRetry={() => void grantsQuery.refetch()}
        />
      ) : grants.length === 0 ? (
        <EmptyState
          title="No repository access grants yet"
          description={
            canRequestGrant
              ? "Submit a repository access request so an organization owner can verify it."
              : "Ask a Technical Lead or Organization Owner to request access for this workspace."
          }
          action={
            canRequestGrant ? (
              <Button variant="primary" size="sm" onClick={() => setRequestOpen(true)}>
                Request Access
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Repository</TableHead>
              <TableHead>Connection</TableHead>
              <TableHead>Verification</TableHead>
              <TableHead>Access</TableHead>
              <TableHead>Note</TableHead>
              <TableHead className="text-right">Actions</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {grants.map((grant) => {
              const accessTone = grant.effective
                ? "success"
                : grant.status === "REVOKED"
                  ? "danger"
                  : "pending";
              const accessLabel = grant.effective
                ? "ENABLED"
                : grant.status === "REVOKED"
                  ? "DISABLED"
                  : "PENDING";

              return (
                <TableRow key={grant.grantId}>
                  <TableCell>
                    <CopyableId value={grant.repositoryConnectionId} />
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={statusTone(grant.status)}>{grant.status}</Lozenge>
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={statusTone(grant.verificationStatus)}>
                      {grant.verificationStatus}
                    </Lozenge>
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={accessTone}>{accessLabel}</Lozenge>
                  </TableCell>
                  <TableCell className="text-[var(--text-secondary)]">
                    {formatGrantReason(
                      grant.status,
                      grant.verificationStatus,
                      grant.effective,
                      grant.effectiveReason,
                    )}
                  </TableCell>
                  <TableCell className="text-right">
                    {grant.status === "ACTIVE" ? (
                      <Button
                        variant="dangerOutline"
                        size="sm"
                        disabled={revokeMutation.isPending}
                        onClick={() => setGrantToRevoke(grant)}
                      >
                        Revoke
                      </Button>
                    ) : (
                      <span className="text-xs text-[var(--text-muted)]">Revoked</span>
                    )}
                  </TableCell>
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      )}

      <Alert variant="info" className="mt-4">
        GitHub repository connection setup will be added in a future release. Enter an existing Repository Connection ID to request access.
      </Alert>

      <RequestGrantDialog
        open={requestOpen}
        onClose={() => setRequestOpen(false)}
        tenantId={tenantId}
        fixedWorkspaceId={workspaceId}
        isTenantOwner={isTenantOwner}
        inferredWorkspaceMembershipId={inferredWorkspaceMembershipId}
        onCreated={() => {
          setActionAlert({
            variant: "success",
            message: "Repository access request submitted and awaiting owner verification.",
          });
        }}
      />

      <Dialog
        open={Boolean(grantToRevoke)}
        onClose={() => setGrantToRevoke(null)}
        title="Revoke Repository Access"
        description="This immediately removes repository permissions for this grant."
        footer={
          <>
            <Button onClick={() => setGrantToRevoke(null)}>Cancel</Button>
            <Button
              variant="dangerOutline"
              disabled={revokeMutation.isPending}
              onClick={() => {
                if (grantToRevoke) {
                  revokeMutation.mutate(grantToRevoke);
                }
              }}
            >
              {revokeMutation.isPending ? "Revoking..." : "Confirm Revoke"}
            </Button>
          </>
        }
      >
        {grantToRevoke ? (
          <p className="text-[13px] text-[var(--text-secondary)]">
            Revoke access for repository{" "}
            <span className="font-mono-meta text-[var(--text-primary)]">
              {shortId(grantToRevoke.repositoryConnectionId)}
            </span>
            ?
          </p>
        ) : null}
      </Dialog>
    </div>
  );
}
