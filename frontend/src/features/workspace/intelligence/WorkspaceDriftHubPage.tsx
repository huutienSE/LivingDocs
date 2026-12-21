import * as React from "react";
import { useQuery } from "@tanstack/react-query";
import { Link, useParams, useSearchParams } from "react-router-dom";
import { describeError } from "@/api/client/problem";
import { listAllWorkspaceRepositoryConnections } from "@/api/githubIntegrationApi";
import {
  listDriftIssues,
  type AnalysisTargetKind,
  type DriftIssueState,
  type FindingSeverity,
} from "@/api/intelligenceApi";
import { queryKeys } from "@/api/queryKeys";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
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

export function WorkspaceDriftHubPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const [searchParams] = useSearchParams();
  const requestedIssueId = searchParams.get("issueId")?.trim() ?? "";
  const { accessContext } = useAuth();

  const grant = accessContext?.workspaceGrants.find((item) => item.workspaceId === workspaceId);
  const canRead = Boolean(grant?.permissions.includes("DRIFT_READ"));
  const hasWorkspaceView = Boolean(grant?.permissions.includes("WORKSPACE_VIEW"));

  const [selectedRepoId, setSelectedRepoId] = React.useState("");
  const [selectedIssueId, setSelectedIssueId] = React.useState(requestedIssueId);

  React.useEffect(() => {
    if (requestedIssueId) {
      setSelectedIssueId(requestedIssueId);
    }
  }, [requestedIssueId]);
  const [stateFilter, setStateFilter] = React.useState<DriftIssueState | "">("");
  const [severityFilter, setSeverityFilter] = React.useState<FindingSeverity | "">("");
  const [targetFilter, setTargetFilter] = React.useState<AnalysisTargetKind | "">("");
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

  if (!canRead) {
    return (
      <div className="space-y-4">
        <h1 className="text-xl font-semibold text-[var(--text-primary)]">Drift Issues</h1>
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

  return (
    <div className="space-y-4">
      <div className="border-b border-[var(--border-hairline)] pb-3.5">
        <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
          Drift Issues
        </h1>
        <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
          Inspect documentation drift and the source changes linked to each issue.
        </p>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--border-hairline)]">
        <div className="flex items-center gap-2 pb-2">
          <Label htmlFor="workspace-drift-repo" className="text-xs">Repository</Label>
          <Select
            id="workspace-drift-repo"
            value={activeRepoId}
            onChange={(event) => {
              setSelectedRepoId(event.target.value);
              setSelectedIssueId("");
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

      {!activeRepoId ? (
        <EmptyState
          title="No connected repositories"
          description="Connect a verified repository before inspecting drift issues."
        />
      ) : (
        <div className="space-y-4">
          <Card className="p-5">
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
              <CardContent>
                {issuesQuery.isLoading ? (
                  <LoadingState label="Loading drift issues..." />
                ) : issuesQuery.isError ? (
                  <ErrorState
                    message={describeError(issuesQuery.error)}
                    onRetry={() => void issuesQuery.refetch()}
                  />
                ) : !issuesQuery.data?.items.length ? (
                  <EmptyState
                    title="No drift issues found"
                    description="Tracked documentation is currently aligned with source revisions."
                  />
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
                </div>
              ) : (
                <Card className="p-6">
                  <EmptyState
                    title="Select a drift issue"
                    description="Choose a row to inspect code diff evidence and commit lineage."
                  />
                </Card>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
