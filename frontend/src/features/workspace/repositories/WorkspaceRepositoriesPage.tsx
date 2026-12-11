import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Plus, RefreshCw } from "lucide-react";
import { Link, useParams, useSearchParams } from "react-router-dom";
import { formatGrantReason } from "@/api/authApi";
import { describeError, isEndpointNotImplemented } from "@/api/client/problem";
import { getSessionConnections, subscribeSessionConnections } from "@/api/client/sessionConnections";
import {
  listAllWorkspaceRepositoryConnections,
  type WorkspaceRepositoryConnectionItem,
} from "@/api/githubIntegrationApi";
import {
  getTrackedBranches,
  listRepositoryCommits,
  listRepositoryPullRequests,
  requestRepositoryResync,
  updateTrackedBranches,
} from "@/api/workspaceExtendedApi";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { cn } from "@/lib/utils";
import { invalidateGrantLists, isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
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
import { GitHubConnectPanel } from "@/features/workspace/repositories/GitHubConnectPanel";
import {
  formatDateTime,
  formatStatusLabel,
  formatWorkflowLabel,
  shortId,
  statusTone,
} from "@/lib/format";

/**
 * Workspace Repositories view for tracking repository grant verification and submitting new requests.
 */
export function WorkspaceRepositoriesPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const [searchParams, setSearchParams] = useSearchParams();
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const tenantId = accessContext?.tenantId ?? "";

  const [requestOpen, setRequestOpen] = React.useState(false);
  const [prefilledConnectionId, setPrefilledConnectionId] = React.useState<string | undefined>(
    undefined,
  );
  const [grantToRevoke, setGrantToRevoke] = React.useState<RepositoryGrant | null>(null);
  const [inspectedRepoId, setInspectedRepoId] = React.useState<string>("");
  const [inspectorTab, setInspectorTab] = React.useState<"branches" | "prs" | "commits">("branches");
  const [branchInput, setBranchInput] = React.useState("");
  const [inspectorMessage, setInspectorMessage] = React.useState<{
    variant: "success" | "info" | "danger";
    text: string;
  } | null>(null);
  const [actionAlert, setActionAlert] = React.useState<{
    variant: "success" | "danger";
    message: string;
  } | null>(null);

  const workspaceGrant = accessContext?.workspaceGrants.find(
    (item) => item.workspaceId === workspaceId,
  );
  const hasWorkspaceView = Boolean(workspaceGrant?.permissions.includes("WORKSPACE_VIEW"));

  const grantsQuery = useQuery({
    queryKey: queryKeys.workspaceGrants(tenantId, workspaceId),
    queryFn: () => listRepositoryGrants(tenantId, workspaceId),
    enabled: Boolean(tenantId && workspaceId),
  });

  const connectionsQuery = useQuery({
    queryKey: queryKeys.workspaceRepositoryConnections(workspaceId),
    queryFn: ({ signal }) => listAllWorkspaceRepositoryConnections(workspaceId, signal),
    enabled: Boolean(workspaceId && hasWorkspaceView),
  });

  const subscribeConnections = React.useCallback(
    (onStoreChange: () => void) => subscribeSessionConnections(onStoreChange),
    [],
  );
  const sessionConnections = React.useSyncExternalStore(
    subscribeConnections,
    () => getSessionConnections(workspaceId),
    () => getSessionConnections(""),
  );

  const connectedRepositories = React.useMemo<WorkspaceRepositoryConnectionItem[]>(() => {
    const serverItems = connectionsQuery.data ?? [];
    const seen = new Set(serverItems.map((item) => item.repositoryConnectionId));
    const extras = sessionConnections.filter((item) => !seen.has(item.repositoryConnectionId));
    return [...serverItems, ...extras];
  }, [connectionsQuery.data, sessionConnections]);

  const repoById = React.useMemo(
    () => new Map(connectedRepositories.map((item) => [item.repositoryConnectionId, item])),
    [connectedRepositories],
  );

  const revokeMutation = useMutation({
    mutationFn: (grant: RepositoryGrant) =>
      revokeRepositoryGrant(tenantId, workspaceId, grant.grantId),
    onMutate: () => {
      setActionAlert(null);
    },
    onSuccess: async () => {
      setGrantToRevoke(null);
      await Promise.all([
        invalidateGrantLists(queryClient, tenantId, workspaceId),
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
      await invalidateGrantLists(queryClient, tenantId, workspaceId);
      setActionAlert({
        variant: "danger",
        message: describeError(error),
      });
    },
  });

  const branchesQuery = useQuery({
    queryKey: queryKeys.repoTrackedBranches(inspectedRepoId),
    queryFn: ({ signal }) => getTrackedBranches(inspectedRepoId, signal),
    enabled: Boolean(inspectedRepoId),
    retry: false,
  });

  const prsQuery = useQuery({
    queryKey: queryKeys.repoPullRequests(inspectedRepoId),
    queryFn: ({ signal }) => listRepositoryPullRequests(inspectedRepoId, signal),
    enabled: Boolean(inspectedRepoId && inspectorTab === "prs"),
    retry: false,
  });

  const commitsQuery = useQuery({
    queryKey: queryKeys.repoCommits(inspectedRepoId),
    queryFn: ({ signal }) => listRepositoryCommits(inspectedRepoId, signal),
    enabled: Boolean(inspectedRepoId && inspectorTab === "commits"),
    retry: false,
  });

  const updateBranchesMutation = useMutation({
    mutationFn: (branches: string[]) => updateTrackedBranches(inspectedRepoId, branches),
    onSuccess: async () => {
      setBranchInput("");
      setInspectorMessage({ variant: "success", text: "Tracked branches updated." });
      await queryClient.invalidateQueries({ queryKey: queryKeys.repoTrackedBranches(inspectedRepoId) });
    },
    onError: (err) => {
      setInspectorMessage({
        variant: isEndpointNotImplemented(err) ? "info" : "danger",
        text: isEndpointNotImplemented(err)
          ? "Tracked branch updates are not enabled in this environment yet."
          : describeError(err),
      });
    },
  });

  const resyncMutation = useMutation({
    mutationFn: (repositoryId: string) => requestRepositoryResync(repositoryId),
    onSuccess: () => setInspectorMessage({ variant: "success", text: "Repository resync requested." }),
    onError: (err) => {
      setInspectorMessage({
        variant: isEndpointNotImplemented(err) ? "info" : "danger",
        text: isEndpointNotImplemented(err)
          ? "Repository resync is not enabled in this environment yet."
          : describeError(err),
      });
    },
  });

  if (!accessContext || !tenantId || !workspaceId) {
    return null;
  }

  const isTenantOwner = accessContext.tenantRoles.includes("TENANT_OWNER");
  const isTechnicalLead = Boolean(workspaceGrant?.roles.includes("TECHNICAL_LEAD"));
  const canConnectGitHub = Boolean(workspaceGrant?.permissions.includes("REPOSITORY_CONNECT"));
  const canReadAnalysis = Boolean(workspaceGrant?.permissions.includes("ANALYSIS_READ"));
  const canReadDrift = Boolean(workspaceGrant?.permissions.includes("DRIFT_READ"));
  const canRequestGrant = isTenantOwner || isTechnicalLead;
  const githubContextId = searchParams.get("githubContextId");
  const showUpdatedColumn = connectedRepositories.some((item) => Boolean(item.updatedAt));

  const grants = grantsQuery.data ?? [];
  const inferredWorkspaceMembershipId = workspaceGrant?.workspaceMembershipId ?? null;

  return (
    <div>
      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Repositories
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Connect GitHub repositories and manage repository access grants for this workspace.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Button
            size="sm"
            onClick={() => {
              void grantsQuery.refetch();
              if (hasWorkspaceView) {
                void connectionsQuery.refetch();
              }
            }}
            disabled={grantsQuery.isFetching || connectionsQuery.isFetching}
          >
            <RefreshCw
              className={
                grantsQuery.isFetching || connectionsQuery.isFetching
                  ? "h-3.5 w-3.5 animate-spin"
                  : "h-3.5 w-3.5"
              }
              aria-hidden="true"
            />
            Refresh
          </Button>
          {canRequestGrant ? (
            <Button
              variant="primary"
              size="sm"
              onClick={() => {
                setPrefilledConnectionId(undefined);
                setRequestOpen(true);
              }}
            >
              <Plus className="h-3.5 w-3.5" aria-hidden="true" />
              Request Access
            </Button>
          ) : null}
        </div>
      </div>

      {canConnectGitHub ? (
        <div className="mb-6">
          <GitHubConnectPanel
            workspaceId={workspaceId}
            initialContextId={githubContextId}
            onClearContextParam={() => setSearchParams({}, { replace: true })}
          />
        </div>
      ) : null}

      <section className="mb-6 space-y-2.5">
        <div className="flex items-center justify-between gap-2">
          <h2 className="text-sm font-semibold text-[var(--text-primary)]">
            Connected Repositories
            {connectedRepositories.length > 0 ? ` (${connectedRepositories.length})` : ""}
          </h2>
        </div>

        {connectionsQuery.isLoading && connectedRepositories.length === 0 ? (
          <LoadingState label="Loading connected repositories..." />
        ) : connectionsQuery.isError && connectedRepositories.length === 0 ? (
          <ErrorState
            message={describeError(connectionsQuery.error)}
            onRetry={() => void connectionsQuery.refetch()}
          />
        ) : connectedRepositories.length === 0 ? (
          <EmptyState
            title="No connected repositories yet"
            description={
              canConnectGitHub
                ? "Connect a GitHub repository above to make it available in this workspace."
                : "Repositories verified for your workspace access grants appear here."
            }
          />
        ) : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Repository</TableHead>
                <TableHead>Default Branch</TableHead>
                <TableHead>Status</TableHead>
                {canReadAnalysis || canReadDrift ? <TableHead>Analysis</TableHead> : null}
                {showUpdatedColumn ? <TableHead>Updated</TableHead> : null}
                <TableHead className="text-right">Actions</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {connectedRepositories.map((conn) => (
                <TableRow key={conn.repositoryConnectionId}>
                  <TableCell>
                    <div className="space-y-0.5">
                      <div className="font-medium text-[var(--text-primary)]">
                        {conn.repositoryFullName ?? "Unnamed repository"}
                      </div>
                      <CopyableId value={conn.repositoryConnectionId} />
                    </div>
                  </TableCell>
                  <TableCell className="font-mono-meta text-xs text-[var(--text-secondary)]">
                    {conn.defaultBranch ?? "—"}
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={statusTone(conn.status)}>
                      {formatWorkflowLabel(conn.status)}
                    </Lozenge>
                  </TableCell>
                  {canReadAnalysis || canReadDrift ? (
                    <TableCell>
                      <div className="flex flex-col gap-0.5">
                        {canReadAnalysis ? (
                          <Link
                            to={`/workspaces/${workspaceId}/repositories/${conn.repositoryConnectionId}/analysis-jobs`}
                            className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                          >
                            Analysis jobs
                          </Link>
                        ) : null}
                        {canReadDrift ? (
                          <Link
                            to={`/workspaces/${workspaceId}/repositories/${conn.repositoryConnectionId}/drift-issues`}
                            className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                          >
                            Drift issues
                          </Link>
                        ) : null}
                      </div>
                    </TableCell>
                  ) : null}
                  {showUpdatedColumn ? (
                    <TableCell className="text-xs text-[var(--text-secondary)]">
                      {formatDateTime(conn.updatedAt)}
                    </TableCell>
                  ) : null}
                    <TableCell className="text-right">
                      <div className="flex justify-end gap-1.5">
                        <Button
                          size="sm"
                          onClick={() => {
                            setInspectedRepoId((prev) =>
                              prev === conn.repositoryConnectionId ? "" : conn.repositoryConnectionId,
                            );
                            setInspectorMessage(null);
                          }}
                        >
                          {inspectedRepoId === conn.repositoryConnectionId ? "Close Inspector" : "Inspect"}
                        </Button>
                        {canRequestGrant ? (
                          <Button
                            size="sm"
                            disabled={conn.status !== "ACTIVE"}
                            onClick={() => {
                              setPrefilledConnectionId(conn.repositoryConnectionId);
                              setRequestOpen(true);
                            }}
                          >
                            Request Access
                          </Button>
                        ) : null}
                      </div>
                    </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}

        {inspectedRepoId ? (
          <Card className="mt-4 space-y-4 p-5">
            <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--border-hairline)] pb-3">
              <div>
                <strong className="text-sm text-[var(--text-primary)]">
                  Repository Inspector:{" "}
                  <span className="font-mono-meta">
                    {repoById.get(inspectedRepoId)?.repositoryFullName ?? shortId(inspectedRepoId)}
                  </span>
                </strong>
              </div>
              <Button
                size="sm"
                disabled={resyncMutation.isPending}
                onClick={() => resyncMutation.mutate(inspectedRepoId)}
              >
                <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                Request Resync
              </Button>
            </div>

            {inspectorMessage ? (
              <Alert variant={inspectorMessage.variant}>{inspectorMessage.text}</Alert>
            ) : null}

            <div className="flex flex-wrap gap-1 border-b border-[var(--border-hairline)]">
              {([
                { id: "branches", label: "Tracked Branches" },
                { id: "prs", label: "Pull Requests" },
                { id: "commits", label: "Commits" },
              ] as const).map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setInspectorTab(tab.id)}
                  className={cn(
                    "border-b-2 px-3 py-1.5 text-xs font-medium",
                    inspectorTab === tab.id
                      ? "border-[var(--accent-primary)] font-semibold text-[var(--accent-hover)]"
                      : "border-transparent text-[var(--text-secondary)] hover:text-[var(--text-primary)]",
                  )}
                >
                  {tab.label}
                </button>
              ))}
            </div>

            {inspectorTab === "branches" ? (
              <div className="space-y-3">
                {branchesQuery.isError && isEndpointNotImplemented(branchesQuery.error) ? (
                  <Alert variant="info">
                    Tracked branch configuration is currently read-only until enabled in this environment.
                  </Alert>
                ) : (
                  <div className="flex flex-wrap gap-1.5">
                    {(branchesQuery.data ?? []).length === 0 ? (
                      <span className="text-xs text-[var(--text-muted)]">
                        Default branch tracking active ({repoById.get(inspectedRepoId)?.defaultBranch ?? "main"}).
                      </span>
                    ) : (
                      branchesQuery.data?.map((branch) => (
                        <Lozenge key={branch}>{branch}</Lozenge>
                      ))
                    )}
                  </div>
                )}
                <form
                  className="flex flex-wrap items-end gap-2"
                  onSubmit={(event) => {
                    event.preventDefault();
                    const trimmed = branchInput.trim();
                    if (!trimmed) return;
                    const next = Array.from(new Set([...(branchesQuery.data ?? []), trimmed]));
                    updateBranchesMutation.mutate(next);
                  }}
                >
                  <div className="min-w-[200px] space-y-1">
                    <Label htmlFor="repo-tracked-branch">Add Tracked Branch Pattern</Label>
                    <Input
                      id="repo-tracked-branch"
                      value={branchInput}
                      onChange={(event) => setBranchInput(event.target.value)}
                      placeholder="release/*"
                      className="font-mono text-xs"
                    />
                  </div>
                  <Button
                    type="submit"
                    size="sm"
                    variant="primary"
                    disabled={!branchInput.trim() || updateBranchesMutation.isPending}
                  >
                    Save Branches
                  </Button>
                </form>
              </div>
            ) : inspectorTab === "prs" ? (
              prsQuery.isError && isEndpointNotImplemented(prsQuery.error) ? (
                <Alert variant="info">
                  Pull request ingestion history is not enabled in this environment yet.
                </Alert>
              ) : prsQuery.isLoading ? (
                <LoadingState label="Loading pull requests..." />
              ) : !(prsQuery.data?.length) ? (
                <EmptyState
                  title="No pull requests ingested"
                  description="Pull requests opened against tracked branches will appear here."
                />
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>PR</TableHead>
                      <TableHead>Title</TableHead>
                      <TableHead>Status</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {prsQuery.data.map((pr) => (
                      <TableRow key={pr.prNumber}>
                        <TableCell className="font-mono-meta">#{pr.prNumber}</TableCell>
                        <TableCell>{pr.title}</TableCell>
                        <TableCell><Lozenge>{pr.status}</Lozenge></TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              )
            ) : commitsQuery.isError && isEndpointNotImplemented(commitsQuery.error) ? (
              <Alert variant="info">
                Commit ingestion history is not enabled in this environment yet.
              </Alert>
            ) : commitsQuery.isLoading ? (
              <LoadingState label="Loading commits..." />
            ) : !(commitsQuery.data?.length) ? (
              <EmptyState
                title="No ingested commits yet"
                description="Recent commits synced from GitHub appear here."
              />
            ) : (
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>Commit SHA</TableHead>
                    <TableHead>Message</TableHead>
                    <TableHead>Author</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {commitsQuery.data.map((commit) => (
                    <TableRow key={commit.commitSha}>
                      <TableCell className="font-mono-meta">{commit.commitSha.slice(0, 8)}</TableCell>
                      <TableCell>{commit.message}</TableCell>
                      <TableCell className="text-xs text-[var(--text-secondary)]">
                        {commit.author ?? "—"}
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            )}
          </Card>
        ) : null}
      </section>

      <div className="space-y-2.5">
        <h2 className="text-sm font-semibold text-[var(--text-primary)]">
          Repository Access Grants
        </h2>

        {!canRequestGrant ? (
          <Alert variant="info">
            Repository access requests can be submitted by a Technical Lead or Organization Owner.
          </Alert>
        ) : null}

        {actionAlert ? (
          <Alert variant={actionAlert.variant}>{actionAlert.message}</Alert>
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
                  ? "Enabled"
                  : grant.status === "REVOKED"
                    ? "Disabled"
                    : "Pending";
                const repoName = repoById.get(grant.repositoryConnectionId)?.repositoryFullName;

                return (
                  <TableRow key={grant.grantId}>
                    <TableCell>
                      {repoName ? (
                        <div className="space-y-0.5">
                          <div className="font-medium text-[var(--text-primary)]">{repoName}</div>
                          <CopyableId value={grant.repositoryConnectionId} />
                        </div>
                      ) : (
                        <CopyableId value={grant.repositoryConnectionId} />
                      )}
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
      </div>

      <RequestGrantDialog
        open={requestOpen}
        onClose={() => {
          setRequestOpen(false);
          setPrefilledConnectionId(undefined);
        }}
        tenantId={tenantId}
        fixedWorkspaceId={workspaceId}
        isTenantOwner={isTenantOwner}
        inferredWorkspaceMembershipId={inferredWorkspaceMembershipId}
        initialRepositoryConnectionId={prefilledConnectionId}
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
              {repoById.get(grantToRevoke.repositoryConnectionId)?.repositoryFullName ??
                shortId(grantToRevoke.repositoryConnectionId)}
            </span>
            ?
          </p>
        ) : null}
      </Dialog>
    </div>
  );
}
