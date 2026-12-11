import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { RefreshCw } from "lucide-react";
import { Link, useParams } from "react-router-dom";
import { describeError, isEndpointNotImplemented } from "@/api/client/problem";
import { listAllWorkspaceRepositoryConnections } from "@/api/githubIntegrationApi";
import {
  listDriftIssues,
  type AnalysisTargetKind,
  type DriftIssueState,
  type FindingSeverity,
} from "@/api/intelligenceApi";
import { queryKeys } from "@/api/queryKeys";
import {
  dismissDriftIssue,
  getCodeDependencies,
  getDriftPolicy,
  listCodeEntities,
  updateDriftPolicy,
} from "@/api/workspaceExtendedApi";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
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
  DriftIssueDetailPanel,
  SeverityBadge,
  stateTone,
} from "@/features/workspace/intelligence/DriftIssueDetailPanel";
import { formatDateTime, formatWorkflowLabel } from "@/lib/format";
import { cn } from "@/lib/utils";

type DriftTab = "issues" | "policy" | "entities";

/**
 * Workspace-level Drift & Code Intelligence hub uniting Drift Issue triage,
 * Metrics & Policy controls, and Code Entities & Dependencies.
 */
export function WorkspaceDriftHubPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const { accessContext } = useAuth();
  const queryClient = useQueryClient();

  const grant = accessContext?.workspaceGrants.find((item) => item.workspaceId === workspaceId);
  const canRead = Boolean(grant?.permissions.includes("DRIFT_READ"));
  const hasWorkspaceView = Boolean(grant?.permissions.includes("WORKSPACE_VIEW"));

  const [activeTab, setActiveTab] = React.useState<DriftTab>("issues");
  const [selectedRepoId, setSelectedRepoId] = React.useState("");
  const [selectedIssueId, setSelectedIssueId] = React.useState("");
  const [stateFilter, setStateFilter] = React.useState<DriftIssueState | "">("");
  const [severityFilter, setSeverityFilter] = React.useState<FindingSeverity | "">("");
  const [targetFilter, setTargetFilter] = React.useState<AnalysisTargetKind | "">("");
  const [dismissReason, setDismissReason] = React.useState("");
  const [actionAlert, setActionAlert] = React.useState<{
    variant: "success" | "info" | "danger";
    text: string;
  } | null>(null);

  const [policySeverity, setPolicySeverity] = React.useState<"LOW" | "MEDIUM" | "HIGH" | "CRITICAL">("LOW");
  const [ignoredPaths, setIgnoredPaths] = React.useState("**/test/**");
  const [selectedSymbol, setSelectedSymbol] = React.useState("");

  const connectionsQuery = useQuery({
    queryKey: queryKeys.workspaceRepositoryConnections(workspaceId),
    queryFn: ({ signal }) => listAllWorkspaceRepositoryConnections(workspaceId, signal),
    enabled: Boolean(workspaceId && hasWorkspaceView && canRead),
    retry: false,
  });

  const repositoryOptions = React.useMemo(() => {
    const items = (connectionsQuery.data ?? []).map((conn) => ({
      id: conn.repositoryConnectionId,
      label: conn.repositoryFullName ?? conn.repositoryConnectionId.slice(0, 8),
    }));
    if (items.length > 0) return items;
    return (grant?.repositoryIds ?? []).map((id) => ({
      id,
      label: `Repository ${id.slice(0, 8)}`,
    }));
  }, [connectionsQuery.data, grant?.repositoryIds]);

  const activeRepoId = selectedRepoId || repositoryOptions[0]?.id || "";

  const issueParams = React.useMemo(
    () => ({
      page: 0,
      size: 20,
      ...(stateFilter ? { state: stateFilter } : {}),
      ...(severityFilter ? { severity: severityFilter } : {}),
      ...(targetFilter ? { targetKind: targetFilter } : {}),
    }),
    [stateFilter, severityFilter, targetFilter],
  );

  const issuesQuery = useQuery({
    queryKey: queryKeys.driftIssues(activeRepoId, issueParams),
    queryFn: () => listDriftIssues(activeRepoId, issueParams),
    enabled: canRead && Boolean(activeRepoId),
    retry: false,
  });

  const policyQuery = useQuery({
    queryKey: queryKeys.repoDriftPolicy(activeRepoId),
    queryFn: ({ signal }) => getDriftPolicy(activeRepoId, signal),
    enabled: canRead && Boolean(activeRepoId) && activeTab === "policy",
    retry: false,
  });

  React.useEffect(() => {
    if (policyQuery.data) {
      setPolicySeverity(policyQuery.data.minimumSeverity);
      setIgnoredPaths(policyQuery.data.ignoredPaths.join(", "));
    }
  }, [policyQuery.data]);

  const entitiesQuery = useQuery({
    queryKey: queryKeys.repoCodeEntities(activeRepoId),
    queryFn: ({ signal }) => listCodeEntities(activeRepoId, signal),
    enabled: canRead && Boolean(activeRepoId) && activeTab === "entities",
    retry: false,
  });

  const dependenciesQuery = useQuery({
    queryKey: queryKeys.repoDependencies(activeRepoId),
    queryFn: ({ signal }) => getCodeDependencies(activeRepoId, signal),
    enabled: canRead && Boolean(activeRepoId) && activeTab === "entities",
    retry: false,
  });

  const dismissMutation = useMutation({
    mutationFn: () => dismissDriftIssue(selectedIssueId, dismissReason.trim()),
    onSuccess: async () => {
      setDismissReason("");
      setActionAlert({ variant: "success", text: "Drift issue dismissed." });
      await queryClient.invalidateQueries({ queryKey: queryKeys.driftIssues(activeRepoId) });
    },
    onError: (error) => {
      setActionAlert({
        variant: isEndpointNotImplemented(error) ? "info" : "danger",
        text: isEndpointNotImplemented(error)
          ? "Guarded drift dismissal is not enabled in this environment yet."
          : describeError(error),
      });
    },
  });

  const savePolicyMutation = useMutation({
    mutationFn: () =>
      updateDriftPolicy(activeRepoId, {
        minimumSeverity: policySeverity,
        ignoredPaths: ignoredPaths
          .split(",")
          .map((item) => item.trim())
          .filter(Boolean),
      }),
    onSuccess: () => setActionAlert({ variant: "success", text: "Drift policy updated." }),
    onError: (error) => {
      setActionAlert({
        variant: isEndpointNotImplemented(error) ? "info" : "danger",
        text: isEndpointNotImplemented(error)
          ? "Policy updates are not enabled in this environment yet."
          : describeError(error),
      });
    },
  });

  if (!canRead) {
    return (
      <div className="space-y-4">
        <h1 className="text-xl font-semibold text-[var(--text-primary)]">Drift &amp; Code Map</h1>
        <EmptyState
          title="Drift permission required"
          description="You need drift inspection permissions in this workspace."
        />
        <Link
          to={`/workspaces/${workspaceId}/repositories`}
          className="text-sm font-medium text-[var(--accent-primary)] hover:underline"
        >
          Back to repositories
        </Link>
      </div>
    );
  }

  const policyUnavailable = policyQuery.isError && isEndpointNotImplemented(policyQuery.error);
  const entitiesUnavailable =
    (entitiesQuery.isError && isEndpointNotImplemented(entitiesQuery.error)) ||
    (dependenciesQuery.isError && isEndpointNotImplemented(dependenciesQuery.error));
  const entities = entitiesQuery.data ?? [];
  const activeFocusSymbol = selectedSymbol || entities[0]?.symbol || "";
  const matchedDep = (dependenciesQuery.data ?? []).find(
    (item) => item.focusSymbol === activeFocusSymbol,
  );

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
            Drift Issues &amp; Code Intelligence
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Triage documentation drift, configure drift policies, and explore code dependency impact.
          </p>
        </div>
        <Button size="sm" onClick={() => void issuesQuery.refetch()} disabled={!activeRepoId}>
          <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
          Refresh
        </Button>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--border-hairline)]">
        <div className="flex gap-1" role="tablist" aria-label="Drift intelligence sections">
          {([
            { id: "issues", label: "Drift Issues" },
            { id: "policy", label: "Metrics & Drift Policy" },
            { id: "entities", label: "Code Entities & Dependencies" },
          ] as const).map((tab) => (
            <button
              key={tab.id}
              type="button"
              role="tab"
              aria-selected={activeTab === tab.id}
              onClick={() => setActiveTab(tab.id)}
              className={cn(
                "border-b-2 px-3 py-2 text-[13px] font-medium",
                activeTab === tab.id
                  ? "border-[var(--accent-primary)] font-semibold text-[var(--accent-hover)]"
                  : "border-transparent text-[var(--text-secondary)] hover:text-[var(--text-primary)]",
              )}
            >
              {tab.label}
            </button>
          ))}
        </div>

        <div className="flex items-center gap-2 pb-2">
          <Label htmlFor="workspace-drift-repo" className="text-xs">Repository</Label>
          <Select
            id="workspace-drift-repo"
            value={activeRepoId}
            onChange={(event) => {
              setSelectedRepoId(event.target.value);
              setSelectedIssueId("");
              setSelectedSymbol("");
            }}
            className="h-8 w-56 text-xs"
            disabled={repositoryOptions.length === 0}
          >
            {repositoryOptions.length === 0 ? (
              <option value="">No connected repositories</option>
            ) : (
              repositoryOptions.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.label}
                </option>
              ))
            )}
          </Select>
        </div>
      </div>

      {actionAlert ? <Alert variant={actionAlert.variant}>{actionAlert.text}</Alert> : null}

      {!activeRepoId ? (
        <EmptyState
          title="No connected repositories"
          description="Connect a verified repository before inspecting drift issues or code entities."
        />
      ) : activeTab === "issues" ? (
        <div className="space-y-4">
          <Card className="p-4">
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-4">
              <div className="space-y-1">
                <Label htmlFor="hub-drift-state">State</Label>
                <Select
                  id="hub-drift-state"
                  value={stateFilter}
                  onChange={(event) => {
                    setStateFilter(event.target.value as DriftIssueState | "");
                    setSelectedIssueId("");
                  }}
                >
                  <option value="">All states</option>
                  <option value="DETECTED">Detected</option>
                  <option value="ANALYZED">Analyzed</option>
                  <option value="SUGGESTED">Suggested</option>
                  <option value="RESOLVED">Resolved</option>
                  <option value="DISMISSED">Dismissed</option>
                </Select>
              </div>
              <div className="space-y-1">
                <Label htmlFor="hub-drift-severity">Severity</Label>
                <Select
                  id="hub-drift-severity"
                  value={severityFilter}
                  onChange={(event) => {
                    setSeverityFilter(event.target.value as FindingSeverity | "");
                    setSelectedIssueId("");
                  }}
                >
                  <option value="">All severities</option>
                  <option value="CRITICAL">Critical</option>
                  <option value="HIGH">High</option>
                  <option value="MEDIUM">Medium</option>
                  <option value="LOW">Low</option>
                </Select>
              </div>
              <div className="space-y-1">
                <Label htmlFor="hub-drift-target">Target</Label>
                <Select
                  id="hub-drift-target"
                  value={targetFilter}
                  onChange={(event) => {
                    setTargetFilter(event.target.value as AnalysisTargetKind | "");
                    setSelectedIssueId("");
                  }}
                >
                  <option value="">All targets</option>
                  <option value="PULL_REQUEST">Pull Request</option>
                  <option value="TRACKED_BRANCH">Branch</option>
                </Select>
              </div>
              <div className="flex items-end">
                <Button
                  size="sm"
                  onClick={() => {
                    setStateFilter("");
                    setSeverityFilter("");
                    setTargetFilter("");
                  }}
                >
                  Clear
                </Button>
              </div>
            </div>
          </Card>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-[minmax(0,1.1fr)_minmax(0,1fr)]">
            <Card>
              <CardHeader>
                <CardTitle>Issues ({issuesQuery.data?.totalElements ?? 0})</CardTitle>
              </CardHeader>
              <CardContent className="p-0">
                {issuesQuery.isLoading ? (
                  <div className="p-4">
                    <LoadingState label="Loading drift issues..." />
                  </div>
                ) : issuesQuery.isError ? (
                  <div className="p-4">
                    <ErrorState
                      message={describeError(issuesQuery.error)}
                      onRetry={() => void issuesQuery.refetch()}
                    />
                  </div>
                ) : !issuesQuery.data?.items.length ? (
                  <div className="p-4">
                    <EmptyState
                      title="No drift issues found"
                      description="Tracked documentation is currently aligned with source revisions."
                    />
                  </div>
                ) : (
                  <div className="overflow-x-auto">
                    <Table>
                      <TableHeader>
                        <TableRow>
                          <TableHead>Issue</TableHead>
                          <TableHead>Severity</TableHead>
                          <TableHead>State</TableHead>
                          <TableHead>Observed</TableHead>
                        </TableRow>
                      </TableHeader>
                      <TableBody>
                        {issuesQuery.data.items.map((item) => (
                          <TableRow
                            key={item.driftIssueId}
                            onClick={() => setSelectedIssueId(item.driftIssueId)}
                            className={cn(
                              "cursor-pointer hover:bg-[var(--bg-hover)]",
                              selectedIssueId === item.driftIssueId ? "bg-[var(--bg-selected)]" : undefined,
                            )}
                          >
                            <TableCell>
                              <CopyableId value={item.driftIssueId} />
                              <div className="mt-0.5 text-xs text-[var(--text-secondary)]">
                                {item.targetRef}
                              </div>
                            </TableCell>
                            <TableCell><SeverityBadge issue={item} /></TableCell>
                            <TableCell>
                              <Lozenge tone={stateTone(item.state)}>
                                {formatWorkflowLabel(item.state)}
                              </Lozenge>
                            </TableCell>
                            <TableCell className="text-xs text-[var(--text-secondary)]">
                              {formatDateTime(item.lastObservedAt)}
                            </TableCell>
                          </TableRow>
                        ))}
                      </TableBody>
                    </Table>
                  </div>
                )}
              </CardContent>
            </Card>

            <div>
              {selectedIssueId ? (
                <div className="space-y-3">
                  <DriftIssueDetailPanel driftIssueId={selectedIssueId} />
                  <Card className="p-4">
                    <form
                      className="flex flex-wrap items-end gap-2"
                      onSubmit={(event) => {
                        event.preventDefault();
                        if (dismissReason.trim()) {
                          dismissMutation.mutate();
                        }
                      }}
                    >
                      <div className="min-w-[180px] flex-1 space-y-1">
                        <Label htmlFor="hub-drift-dismiss-reason">Dismiss Reason</Label>
                        <Input
                          id="hub-drift-dismiss-reason"
                          value={dismissReason}
                          onChange={(event) => setDismissReason(event.target.value)}
                          placeholder="Audit justification..."
                        />
                      </div>
                      <Button
                        type="submit"
                        size="sm"
                        variant="dangerOutline"
                        disabled={!dismissReason.trim() || dismissMutation.isPending}
                      >
                        Dismiss Issue
                      </Button>
                    </form>
                  </Card>
                </div>
              ) : (
                <Card className="p-6">
                  <EmptyState
                    title="Select a drift issue"
                    description="Choose a row to inspect code diff evidence, commit lineage, and resolution options."
                  />
                </Card>
              )}
            </div>
          </div>
        </div>
      ) : activeTab === "policy" ? (
        <div className="space-y-4">
          {policyUnavailable ? (
            <Alert variant="info">
              Drift policy management is currently in read-only mode until enabled for this organization.
            </Alert>
          ) : policyQuery.isError ? (
            <ErrorState
              message={describeError(policyQuery.error)}
              onRetry={() => void policyQuery.refetch()}
            />
          ) : null}

          <Card className="p-5">
            <h2 className="mb-3 text-sm font-semibold text-[var(--text-primary)]">
              Repository Drift Policy
            </h2>
            <form
              className="grid max-w-2xl grid-cols-1 gap-3 sm:grid-cols-2"
              onSubmit={(event) => {
                event.preventDefault();
                savePolicyMutation.mutate();
              }}
            >
              <div className="space-y-1">
                <Label htmlFor="hub-policy-severity">Minimum Drift Severity</Label>
                <Select
                  id="hub-policy-severity"
                  value={policySeverity}
                  onChange={(event) =>
                    setPolicySeverity(event.target.value as "LOW" | "MEDIUM" | "HIGH" | "CRITICAL")
                  }
                  disabled={policyUnavailable}
                >
                  <option value="LOW">Low (track all changes)</option>
                  <option value="MEDIUM">Medium and above</option>
                  <option value="HIGH">High and critical</option>
                  <option value="CRITICAL">Critical only</option>
                </Select>
              </div>
              <div className="space-y-1">
                <Label htmlFor="hub-policy-paths">Ignored Path Patterns</Label>
                <Input
                  id="hub-policy-paths"
                  value={ignoredPaths}
                  onChange={(event) => setIgnoredPaths(event.target.value)}
                  readOnly={policyUnavailable}
                  className="font-mono text-xs"
                />
              </div>
              <div className="sm:col-span-2">
                <Button
                  type="submit"
                  size="sm"
                  variant="primary"
                  disabled={policyUnavailable || savePolicyMutation.isPending}
                >
                  Save Drift Policy
                </Button>
              </div>
            </form>
          </Card>
        </div>
      ) : (
        <div className="space-y-4">
          {entitiesUnavailable ? (
            <Alert variant="info">
              Code Entity indexing and dependency graph views are read-only until enabled on this repository.
            </Alert>
          ) : null}

          <Card>
            <CardHeader>
              <CardTitle>Indexed Code Entities ({entities.length})</CardTitle>
            </CardHeader>
            <CardContent className="p-0">
              {entitiesQuery.isLoading ? (
                <div className="p-4">
                  <LoadingState label="Loading indexed code entities..." />
                </div>
              ) : entities.length === 0 ? (
                <div className="p-4">
                  <EmptyState
                    title="No code entities available"
                    description="Indexed methods, controllers, and schemas will appear here after repository analysis."
                  />
                </div>
              ) : (
                <div className="overflow-x-auto">
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>Symbol</TableHead>
                        <TableHead>Kind</TableHead>
                        <TableHead>Path</TableHead>
                        <TableHead>Linked Docs</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {entities.map((entity) => (
                        <TableRow
                          key={entity.entityId}
                          onClick={() => setSelectedSymbol(entity.symbol)}
                          className={cn(
                            "cursor-pointer hover:bg-[var(--bg-hover)]",
                            activeFocusSymbol === entity.symbol ? "bg-[var(--bg-selected)]" : undefined,
                          )}
                        >
                          <TableCell className="font-mono-meta font-semibold">{entity.symbol}</TableCell>
                          <TableCell>{entity.kind}</TableCell>
                          <TableCell className="font-mono-meta text-xs">{entity.sourcePath}</TableCell>
                          <TableCell className="tabular-nums">{entity.linkedDocumentCount ?? 0}</TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                </div>
              )}
            </CardContent>
          </Card>

          <Card className="p-5">
            <h2 className="mb-3 text-sm font-semibold text-[var(--text-primary)]">
              Dependency Graph {activeFocusSymbol ? `— ${activeFocusSymbol}` : ""}
            </h2>
            <div className="grid grid-cols-1 gap-3 md:grid-cols-3">
              <div className="space-y-2">
                <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                  Upstream Callers
                </div>
                {(matchedDep?.upstreamCallers ?? []).length === 0 ? (
                  <div className="rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-2.5 text-xs text-[var(--text-muted)]">
                    No upstream callers recorded
                  </div>
                ) : (
                  matchedDep?.upstreamCallers.map((item) => (
                    <div
                      key={item}
                      className="font-mono-meta rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-2.5 text-xs"
                    >
                      {item}
                    </div>
                  ))
                )}
              </div>

              <div className="space-y-2">
                <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                  Selected Entity
                </div>
                <div className="font-mono-meta rounded-[4px] border border-[var(--accent-border)] bg-[var(--bg-selected)] p-3 text-xs font-semibold text-[var(--accent-hover)]">
                  {activeFocusSymbol || "No entity selected"}
                </div>
              </div>

              <div className="space-y-2">
                <div className="text-[11px] font-semibold uppercase text-[var(--text-muted)]">
                  Downstream Dependencies
                </div>
                {(matchedDep?.downstreamDependencies ?? []).length === 0 ? (
                  <div className="rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-2.5 text-xs text-[var(--text-muted)]">
                    No downstream dependencies recorded
                  </div>
                ) : (
                  matchedDep?.downstreamDependencies.map((item) => (
                    <div
                      key={item}
                      className="font-mono-meta rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-2.5 text-xs"
                    >
                      {item}
                    </div>
                  ))
                )}
              </div>
            </div>
          </Card>
        </div>
      )}
    </div>
  );
}
