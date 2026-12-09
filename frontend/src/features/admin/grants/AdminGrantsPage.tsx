import * as React from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Plus, RefreshCw } from "lucide-react";
import { formatGrantReason } from "@/api/authApi";
import { ApiProblemError, describeError } from "@/api/client/problem";
import {
  isGrantSelfRequested,
  markGrantSelfRequested,
  subscribeSelfRequestedGrants,
} from "@/api/client/selfRequestedGrants";
import { invalidateGrantLists, isAuthzErrorRequiringRefresh } from "@/api/queryKeys";
import { revokeRepositoryGrant, verifyRepositoryGrant } from "@/api/repositoryGrantApi";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Dialog } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Select } from "@/components/ui/select";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import {
  useOrganizationGrants,
  type EnrichedRepositoryGrant,
} from "@/features/admin/grants/useOrganizationGrants";
import { RequestGrantDialog } from "@/features/grants/RequestGrantDialog";
import { formatDateTime, formatStatusLabel, shortId, statusTone } from "@/lib/format";
import { cn } from "@/lib/utils";

type GrantFilter = "ALL" | "PENDING" | "VERIFIED" | "REVOKED";

function matchesFilter(grant: EnrichedRepositoryGrant, filter: GrantFilter): boolean {
  switch (filter) {
    case "PENDING":
      return grant.status === "ACTIVE" && grant.verificationStatus === "PENDING";
    case "VERIFIED":
      return grant.status === "ACTIVE" && grant.verificationStatus === "VERIFIED";
    case "REVOKED":
      return grant.status === "REVOKED";
    default:
      return true;
  }
}

/**
 * Tenant Owner Repository Access Queue for reviewing, verifying, and revoking workspace grants.
 */
export function AdminGrantsPage() {
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const tenantId = accessContext?.tenantId ?? "";

  const [statusFilter, setStatusFilter] = React.useState<GrantFilter>("ALL");
  const [workspaceFilter, setWorkspaceFilter] = React.useState<string>("ALL");
  const [searchTerm, setSearchTerm] = React.useState("");
  const [selectedGrantId, setSelectedGrantId] = React.useState<string | null>(null);
  const [requestOpen, setRequestOpen] = React.useState(false);
  const [grantToRevoke, setGrantToRevoke] = React.useState<EnrichedRepositoryGrant | null>(null);
  const [actionAlert, setActionAlert] = React.useState<{
    variant: "success" | "warning" | "danger";
    message: string;
  } | null>(null);

  const [, forceSelfSync] = React.useReducer((count: number) => count + 1, 0);
  React.useEffect(() => subscribeSelfRequestedGrants(forceSelfSync), []);

  const { workspaces, grants, incomplete, isLoading, isFetching, error, refetchAll } =
    useOrganizationGrants(tenantId);

  const checkSelfRequested = React.useCallback(
    (grant: EnrichedRepositoryGrant): boolean => {
      return grant.operatorIdentityId
        ? grant.operatorIdentityId === accessContext?.identityId
        : isGrantSelfRequested(grant.grantId);
    },
    [accessContext?.identityId],
  );

  const verifyMutation = useMutation({
    mutationFn: (grant: EnrichedRepositoryGrant) =>
      verifyRepositoryGrant(tenantId, grant.workspaceId, grant.grantId),
    onMutate: () => {
      setActionAlert(null);
    },
    onSuccess: async (updated) => {
      await Promise.all([
        invalidateGrantLists(queryClient, tenantId, updated.workspaceId),
        refreshAccessContext(),
      ]);
      setActionAlert({
        variant: "success",
        message: "Repository access request verified and activated.",
      });
    },
    onError: async (err, grant) => {
      if (err instanceof ApiProblemError && err.code === "SELF_VERIFICATION_DENIED") {
        markGrantSelfRequested(grant.grantId);
        setActionAlert({
          variant: "warning",
          message: describeError(err),
        });
        return;
      }
      if (isAuthzErrorRequiringRefresh(err)) {
        await refreshAccessContext();
      }
      await invalidateGrantLists(queryClient, tenantId, grant.workspaceId);
      setActionAlert({
        variant: "danger",
        message: describeError(err),
      });
    },
  });

  const revokeMutation = useMutation({
    mutationFn: (grant: EnrichedRepositoryGrant) =>
      revokeRepositoryGrant(tenantId, grant.workspaceId, grant.grantId),
    onMutate: () => {
      setActionAlert(null);
    },
    onSuccess: async (updated) => {
      setGrantToRevoke(null);
      await Promise.all([
        invalidateGrantLists(queryClient, tenantId, updated.workspaceId),
        refreshAccessContext(),
      ]);
      setActionAlert({
        variant: "success",
        message: "Repository access grant revoked.",
      });
    },
    onError: async (err, grant) => {
      setGrantToRevoke(null);
      if (isAuthzErrorRequiringRefresh(err)) {
        await refreshAccessContext();
      }
      await invalidateGrantLists(queryClient, tenantId, grant.workspaceId);
      setActionAlert({
        variant: "danger",
        message: describeError(err),
      });
    },
  });

  const pendingTotal = grants.filter((g) => matchesFilter(g, "PENDING")).length;
  const verifiedTotal = grants.filter((g) => matchesFilter(g, "VERIFIED")).length;
  const revokedTotal = grants.filter((g) => matchesFilter(g, "REVOKED")).length;
  const workspaceOptions = new Map([
    ...grants.map((grant) => [grant.workspaceId, grant.workspaceName] as const),
    ...workspaces.map((workspace) => [workspace.workspaceId, workspace.name] as const),
  ]);

  const normalizedQuery = searchTerm.trim().toLowerCase();
  const filteredGrants = grants.filter((grant) => {
    if (!matchesFilter(grant, statusFilter)) {
      return false;
    }
    if (workspaceFilter !== "ALL" && grant.workspaceId !== workspaceFilter) {
      return false;
    }
    if (normalizedQuery) {
      const haystack = [
        grant.workspaceName,
        grant.repositoryConnectionId,
        grant.grantId,
        grant.workspaceMembershipId,
        grant.memberEmail ?? "",
      ]
        .join(" ")
        .toLowerCase();
      if (!haystack.includes(normalizedQuery)) {
        return false;
      }
    }
    return true;
  });

  const firstVisibleGrantId = filteredGrants[0]?.grantId ?? null;
  const selectedStillVisible = Boolean(
    selectedGrantId && filteredGrants.some((g) => g.grantId === selectedGrantId),
  );

  React.useEffect(() => {
    if (!firstVisibleGrantId) {
      if (selectedGrantId !== null) {
        setSelectedGrantId(null);
      }
      return;
    }
    if (!selectedStillVisible) {
      setSelectedGrantId(firstVisibleGrantId);
    }
  }, [firstVisibleGrantId, selectedStillVisible, selectedGrantId]);

  if (!accessContext || !tenantId) {
    return null;
  }

  const selectedGrant =
    filteredGrants.find((g) => g.grantId === selectedGrantId) ?? filteredGrants[0] ?? null;

  const filterButtons: Array<{ key: GrantFilter; label: string; count: number }> = [
    { key: "ALL", label: "All", count: grants.length },
    { key: "PENDING", label: "Pending", count: pendingTotal },
    { key: "VERIFIED", label: "Verified", count: verifiedTotal },
    { key: "REVOKED", label: "Revoked", count: revokedTotal },
  ];

  return (
    <div>
      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Repository Access Queue
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Review and verify repository access requests from technical leads before teams begin authoring.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Button size="sm" onClick={() => void refetchAll()} disabled={isFetching}>
            <RefreshCw
              className={isFetching ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
              aria-hidden="true"
            />
            Refresh
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={workspaces.length === 0}
            onClick={() => setRequestOpen(true)}
          >
            <Plus className="h-3.5 w-3.5" aria-hidden="true" />
            New Request
          </Button>
        </div>
      </div>

      {actionAlert ? (
        <Alert variant={actionAlert.variant} className="mb-4">
          {actionAlert.message}
        </Alert>
      ) : null}
      {incomplete ? (
        <Alert variant="warning" className="mb-4">
          Some access requests could not be loaded. Filters and counts apply to the requests shown.
        </Alert>
      ) : null}

      <div className="mb-4 grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Card className="p-3.5">
          <div className="text-xs font-medium text-[var(--text-secondary)]">Pending Review</div>
          <div className="mt-1 text-xl font-semibold text-[var(--pending-text)]">
            {pendingTotal}
          </div>
        </Card>
        <Card className="p-3.5">
          <div className="text-xs font-medium text-[var(--text-secondary)]">Verified</div>
          <div className="mt-1 text-xl font-semibold text-[var(--success-text)]">
            {verifiedTotal}
          </div>
        </Card>
        <Card className="p-3.5">
          <div className="text-xs font-medium text-[var(--text-secondary)]">Revoked</div>
          <div className="mt-1 text-xl font-semibold text-[var(--text-primary)]">
            {revokedTotal}
          </div>
        </Card>
        <Card className="p-3.5">
          <div className="text-xs font-medium text-[var(--text-secondary)]">Total Requests</div>
          <div className="mt-1 text-xl font-semibold text-[var(--text-primary)]">
            {grants.length}
          </div>
        </Card>
      </div>

      <div className="mb-3 flex flex-col justify-between gap-2.5 lg:flex-row lg:items-center">
        <div
          role="group"
          aria-label="Filter requests by verification status"
          className="inline-flex w-fit overflow-hidden rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)]"
        >
          {filterButtons.map((btn, idx) => (
            <button
              key={btn.key}
              type="button"
              onClick={() => setStatusFilter(btn.key)}
              className={cn(
                "px-2.5 py-1.5 text-xs font-medium",
                idx > 0 && "border-l border-[var(--border-default)]",
                statusFilter === btn.key
                  ? "bg-[var(--bg-surface)] font-semibold text-[var(--text-primary)]"
                  : "text-[var(--text-secondary)] hover:bg-[var(--bg-subtle)] hover:text-[var(--text-primary)]",
              )}
            >
              {btn.label} ({btn.count})
            </button>
          ))}
        </div>

        <div className="flex flex-col gap-2 sm:flex-row sm:items-center">
          <Select
            aria-label="Filter by workspace"
            value={workspaceFilter}
            onChange={(event) => setWorkspaceFilter(event.target.value)}
            className="h-[30px] w-full sm:w-48"
          >
            <option value="ALL">All workspaces</option>
            {[...workspaceOptions].map(([id, name]) => (
              <option key={id} value={id}>
                {name}
              </option>
            ))}
          </Select>

          <Input
            type="search"
            aria-label="Search requests"
            placeholder="Filter by workspace or repository..."
            value={searchTerm}
            onChange={(event) => setSearchTerm(event.target.value)}
            className="h-[30px] w-full sm:w-64"
          />
        </div>
      </div>

      {isLoading ? (
        <LoadingState label="Loading repository access queue..." />
      ) : error ? (
        <ErrorState message={describeError(error)} onRetry={() => void refetchAll()} />
      ) : filteredGrants.length === 0 ? (
        <EmptyState
          title={
            grants.length === 0
              ? "No repository access requests yet"
              : "No requests match your filters"
          }
          description={
            grants.length === 0
              ? "Access requests from technical leads or organization owners will appear here."
              : "Try clearing the search query or switching the status filter."
          }
        />
      ) : (
        <>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Workspace</TableHead>
                <TableHead>Repository</TableHead>
                <TableHead>Member</TableHead>
                <TableHead>Status</TableHead>
                <TableHead>Verification</TableHead>
                <TableHead className="text-right">Actions</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {filteredGrants.map((grant) => {
                const isSelected = selectedGrant?.grantId === grant.grantId;
                const isPending =
                  grant.status === "ACTIVE" && grant.verificationStatus === "PENDING";
                const isActive = grant.status === "ACTIVE";
                const selfRequested = checkSelfRequested(grant);

                return (
                  <TableRow
                    key={grant.grantId}
                    onClick={() => setSelectedGrantId(grant.grantId)}
                    className={cn(
                      "cursor-pointer",
                      isSelected && "bg-[var(--bg-selected)] hover:bg-[var(--bg-selected)]",
                    )}
                  >
                    <TableCell className="font-medium text-[var(--text-primary)]">
                      {grant.workspaceName}
                    </TableCell>
                    <TableCell>
                      <CopyableId value={grant.repositoryConnectionId} />
                    </TableCell>
                    <TableCell>
                      <div className="flex items-center gap-1.5">
                        <span
                          className="font-mono-meta text-[var(--text-secondary)]"
                          title={grant.workspaceMembershipId}
                        >
                          {grant.memberEmail || shortId(grant.workspaceMembershipId)}
                        </span>
                        {selfRequested ? <Lozenge>YOU</Lozenge> : null}
                      </div>
                    </TableCell>
                    <TableCell>
                      <Lozenge tone={statusTone(grant.status)}>
                        {formatStatusLabel(grant.status)}
                      </Lozenge>
                    </TableCell>
                    <TableCell>
                      <Lozenge tone={statusTone(grant.verificationStatus)}>
                        {formatStatusLabel(grant.verificationStatus)}
                      </Lozenge>
                    </TableCell>
                    <TableCell className="text-right" onClick={(e) => e.stopPropagation()}>
                      <div className="inline-flex flex-col items-end gap-1">
                        <div className="inline-flex items-center gap-1.5">
                          {isPending ? (
                            <Button
                              variant="primary"
                              size="sm"
                              disabled={selfRequested || verifyMutation.isPending}
                              title={
                                selfRequested
                                  ? "You cannot verify your own request"
                                  : "Verify repository connection and activate access"
                              }
                              onClick={() => verifyMutation.mutate(grant)}
                            >
                              Verify
                            </Button>
                          ) : null}
                          {isActive ? (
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
                        </div>
                        {isPending && selfRequested ? (
                          <span className="text-[11px] text-[var(--text-muted)]">
                            Requires another owner
                          </span>
                        ) : null}
                      </div>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>

          {selectedGrant ? (
            <Card className="mt-4 p-4">
              <div className="mb-3 flex items-center justify-between gap-2 border-b border-[var(--border-hairline)] pb-2.5">
                <h2 className="text-[13px] font-semibold text-[var(--text-primary)]">
                  Request Details
                </h2>
                <CopyableId value={selectedGrant.grantId} />
              </div>

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <div>
                  <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                    Workspace
                  </div>
                  <div className="mt-0.5 text-[13px] font-medium text-[var(--text-primary)]">
                    {selectedGrant.workspaceName}
                  </div>
                </div>
                <div>
                  <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                    Repository Connection
                  </div>
                  <div className="mt-0.5">
                    <CopyableId value={selectedGrant.repositoryConnectionId} full />
                  </div>
                </div>
                <div>
                  <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                    Workspace Membership
                  </div>
                  <div className="mt-0.5">
                    <CopyableId value={selectedGrant.workspaceMembershipId} full />
                    {selectedGrant.memberEmail ? (
                      <div className="mt-1 break-all text-xs">{selectedGrant.memberEmail}</div>
                    ) : null}
                  </div>
                </div>
                <div>
                  <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                    Access Status
                  </div>
                  <div className="mt-0.5 text-[13px] text-[var(--text-secondary)]">
                    {formatGrantReason(
                      selectedGrant.status,
                      selectedGrant.verificationStatus,
                      selectedGrant.effective,
                      selectedGrant.effectiveReason,
                    )}
                  </div>
                </div>
                <div>
                  <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                    Verified At
                  </div>
                  <div className="mt-0.5 text-[13px] text-[var(--text-secondary)]">
                    {formatDateTime(selectedGrant.verifiedAt)}
                  </div>
                </div>
                <div>
                  <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                    Ended At
                  </div>
                  <div className="mt-0.5 text-[13px] text-[var(--text-secondary)]">
                    {formatDateTime(selectedGrant.endedAt)}
                  </div>
                </div>
              </div>

              <div className="mt-3 border-t border-[var(--border-hairline)] pt-2.5 text-xs text-[var(--text-secondary)]">
                <strong className="font-semibold text-[var(--text-primary)]">Note:</strong>{" "}
                {selectedGrant.provenance?.trim()
                  ? selectedGrant.provenance
                  : "Access justification is stored on the server when submitted."}
              </div>
            </Card>
          ) : null}
        </>
      )}

      <RequestGrantDialog
        open={requestOpen}
        onClose={() => setRequestOpen(false)}
        tenantId={tenantId}
        workspaces={workspaces}
        isTenantOwner
        onCreated={() => {
          setActionAlert({
            variant: "warning",
            message:
              "Repository access request created as pending. Ask another owner to verify it.",
          });
        }}
      />

      <Dialog
        open={Boolean(grantToRevoke)}
        onClose={() => setGrantToRevoke(null)}
        title="Revoke Repository Access"
        description="Revoking immediately disables document authoring and review permissions for this repository."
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
            Revoke repository access in{" "}
            <strong className="font-semibold text-[var(--text-primary)]">
              {grantToRevoke.workspaceName}
            </strong>{" "}
            for repository{" "}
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
