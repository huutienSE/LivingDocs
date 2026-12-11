import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Play, RefreshCw } from "lucide-react";
import { Link, useParams } from "react-router-dom";
import { describeError, isEndpointNotImplemented } from "@/api/client/problem";
import { listAllWorkspaceRepositoryConnections } from "@/api/githubIntegrationApi";
import {
  IN_FLIGHT_JOB_STATUSES,
  listAnalysisJobs,
  type AnalysisJobStatus,
} from "@/api/intelligenceApi";
import { queryKeys } from "@/api/queryKeys";
import { replayAnalysisJob, triggerAnalysisJob } from "@/api/workspaceExtendedApi";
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
  AnalysisJobDetailPanel,
  jobStatusTone,
  outcomeLabel,
} from "@/features/workspace/intelligence/AnalysisJobDetailPanel";
import { formatDateTime, formatWorkflowLabel } from "@/lib/format";
import { cn } from "@/lib/utils";

/**
 * Workspace-level Analysis Jobs hub allowing repository switching, status filtering,
 * job inspection, and manual trigger/replay controls.
 */
export function WorkspaceAnalysisHubPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const { accessContext } = useAuth();
  const queryClient = useQueryClient();

  const grant = accessContext?.workspaceGrants.find((item) => item.workspaceId === workspaceId);
  const canRead = Boolean(grant?.permissions.includes("ANALYSIS_READ"));
  const canTrigger = Boolean(grant?.permissions.includes("ANALYSIS_TRIGGER"));
  const hasWorkspaceView = Boolean(grant?.permissions.includes("WORKSPACE_VIEW"));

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

  const [selectedRepoId, setSelectedRepoId] = React.useState("");
  const activeRepoId = selectedRepoId || repositoryOptions[0]?.id || "";
  const [statusFilter, setStatusFilter] = React.useState<AnalysisJobStatus | "">("");
  const [selectedJobId, setSelectedJobId] = React.useState("");
  const [triggerOpen, setTriggerOpen] = React.useState(false);
  const [targetKind, setTargetKind] = React.useState("TRACKED_BRANCH");
  const [targetRef, setTargetRef] = React.useState("main");
  const [actionAlert, setActionAlert] = React.useState<{
    variant: "success" | "info" | "danger";
    text: string;
  } | null>(null);

  const params = React.useMemo(
    () => ({ page: 0, size: 20, ...(statusFilter ? { status: statusFilter } : {}) }),
    [statusFilter],
  );

  const jobsQuery = useQuery({
    queryKey: queryKeys.analysisJobs(activeRepoId, params),
    queryFn: () => listAnalysisJobs(activeRepoId, params),
    enabled: canRead && Boolean(activeRepoId),
    retry: false,
    refetchInterval: (query) =>
      query.state.data?.items.some((job) => IN_FLIGHT_JOB_STATUSES.includes(job.status))
        ? 5000
        : false,
  });

  const triggerMutation = useMutation({
    mutationFn: () =>
      triggerAnalysisJob({
        repositoryId: activeRepoId,
        targetKind,
        targetRef: targetRef.trim() || "main",
      }),
    onSuccess: async () => {
      setTriggerOpen(false);
      setActionAlert({ variant: "success", text: "Analysis job queued." });
      await queryClient.invalidateQueries({ queryKey: queryKeys.analysisJobs(activeRepoId) });
    },
    onError: (error) => {
      if (isEndpointNotImplemented(error)) {
        setActionAlert({
          variant: "info",
          text: "Manual job triggering is not enabled in this environment yet.",
        });
        return;
      }
      setActionAlert({ variant: "danger", text: describeError(error) });
    },
  });

  const replayMutation = useMutation({
    mutationFn: (jobId: string) => replayAnalysisJob(jobId),
    onSuccess: async () => {
      setActionAlert({ variant: "success", text: "Analysis replay requested." });
      await queryClient.invalidateQueries({ queryKey: queryKeys.analysisJobs(activeRepoId) });
    },
    onError: (error) => {
      setActionAlert({
        variant: isEndpointNotImplemented(error) ? "info" : "danger",
        text: isEndpointNotImplemented(error)
          ? "Job replay is not enabled in this environment yet."
          : describeError(error),
      });
    },
  });

  if (!canRead) {
    return (
      <div className="space-y-4">
        <h1 className="text-xl font-semibold text-[var(--text-primary)]">Analysis Jobs</h1>
        <EmptyState
          title="Analysis permission required"
          description="You need permission to view repository analysis jobs in this workspace."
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
      <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
            Analysis Jobs
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Track source diff runs, inspect commit evidence, and trigger or replay analysis.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {canTrigger && activeRepoId ? (
            <Button size="sm" variant="primary" onClick={() => setTriggerOpen((prev) => !prev)}>
              <Play className="h-3.5 w-3.5" aria-hidden="true" />
              Trigger Analysis
            </Button>
          ) : null}
          <Button size="sm" onClick={() => void jobsQuery.refetch()} disabled={!activeRepoId}>
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            Refresh
          </Button>
        </div>
      </div>

      {actionAlert ? <Alert variant={actionAlert.variant}>{actionAlert.text}</Alert> : null}

      {triggerOpen ? (
        <Card className="p-4">
          <form
            className="grid grid-cols-1 gap-3 sm:grid-cols-3"
            onSubmit={(event) => {
              event.preventDefault();
              triggerMutation.mutate();
            }}
          >
            <div className="space-y-1">
              <Label htmlFor="hub-trigger-kind">Target Type</Label>
              <Select
                id="hub-trigger-kind"
                value={targetKind}
                onChange={(event) => setTargetKind(event.target.value)}
              >
                <option value="TRACKED_BRANCH">Branch</option>
                <option value="PULL_REQUEST">Pull Request</option>
              </Select>
            </div>
            <div className="space-y-1">
              <Label htmlFor="hub-trigger-ref">Branch or PR Ref</Label>
              <Input
                id="hub-trigger-ref"
                value={targetRef}
                onChange={(event) => setTargetRef(event.target.value)}
                placeholder="main"
              />
            </div>
            <div className="flex items-end gap-2">
              <Button type="submit" size="sm" variant="primary" disabled={triggerMutation.isPending}>
                {triggerMutation.isPending ? "Starting..." : "Run Job"}
              </Button>
              <Button type="button" size="sm" onClick={() => setTriggerOpen(false)}>
                Cancel
              </Button>
            </div>
          </form>
        </Card>
      ) : null}

      <Card className="p-4">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div className="min-w-[220px] space-y-1">
            <Label htmlFor="workspace-jobs-repo">Repository</Label>
            <Select
              id="workspace-jobs-repo"
              value={activeRepoId}
              onChange={(event) => {
                setSelectedRepoId(event.target.value);
                setSelectedJobId("");
              }}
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

          <div className="flex flex-wrap gap-1.5">
            {(["", "CLAIMED", "COMPLETED", "FAILED"] as const).map((status) => (
              <button
                key={status || "ALL"}
                type="button"
                onClick={() => {
                  setStatusFilter(status);
                  setSelectedJobId("");
                }}
                className={cn(
                  "h-7 rounded-[4px] border px-2.5 text-xs font-medium",
                  statusFilter === status
                    ? "border-[var(--accent-border)] bg-[var(--bg-selected)] font-semibold text-[var(--accent-hover)]"
                    : "border-[var(--border-default)] bg-[var(--bg-surface)] text-[var(--text-secondary)] hover:bg-[var(--bg-hover)]",
                )}
              >
                {status === "" ? "All" : formatWorkflowLabel(status)}
              </button>
            ))}
          </div>
        </div>
      </Card>

      {!activeRepoId ? (
        <EmptyState
          title="No connected repositories"
          description="Connect a verified GitHub repository in Repositories before running or viewing analysis jobs."
        />
      ) : (
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-[minmax(0,1.1fr)_minmax(0,1fr)]">
          <Card>
            <CardHeader>
              <CardTitle>Jobs ({jobsQuery.data?.totalElements ?? 0})</CardTitle>
            </CardHeader>
            <CardContent className="p-0">
              {jobsQuery.isLoading ? (
                <div className="p-4">
                  <LoadingState label="Loading analysis jobs..." />
                </div>
              ) : jobsQuery.isError ? (
                <div className="p-4">
                  <ErrorState
                    message={describeError(jobsQuery.error)}
                    onRetry={() => void jobsQuery.refetch()}
                  />
                </div>
              ) : !jobsQuery.data?.items.length ? (
                <div className="p-4">
                  <EmptyState
                    title="No analysis jobs yet"
                    description="Jobs appear automatically when commits or pull requests are analyzed."
                  />
                </div>
              ) : (
                <div className="overflow-x-auto">
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>Job</TableHead>
                        <TableHead>Target</TableHead>
                        <TableHead>Status</TableHead>
                        <TableHead>Updated</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {jobsQuery.data.items.map((item) => (
                        <TableRow
                          key={item.jobId}
                          onClick={() => setSelectedJobId(item.jobId)}
                          className={cn(
                            "cursor-pointer hover:bg-[var(--bg-hover)]",
                            selectedJobId === item.jobId ? "bg-[var(--bg-selected)]" : undefined,
                          )}
                        >
                          <TableCell><CopyableId value={item.jobId} /></TableCell>
                          <TableCell>
                            <div className="text-xs font-medium text-[var(--text-primary)]">
                              {item.sourceBinding.targetRef}
                            </div>
                            <div className="font-mono-meta text-[11px] text-[var(--text-muted)]">
                              {item.sourceBinding.targetSha.slice(0, 8)}
                            </div>
                          </TableCell>
                          <TableCell>
                            <Lozenge tone={jobStatusTone(item.status)}>
                              {formatWorkflowLabel(item.status)}
                            </Lozenge>
                            <div className="mt-0.5 text-[11px] text-[var(--text-secondary)]">
                              {outcomeLabel(item.overallOutcome)}
                            </div>
                          </TableCell>
                          <TableCell className="text-xs text-[var(--text-secondary)]">
                            {formatDateTime(item.updatedAt)}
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
            {selectedJobId ? (
              <div className="space-y-3">
                {canTrigger ? (
                  <div className="flex justify-end">
                    <Button
                      size="sm"
                      onClick={() => replayMutation.mutate(selectedJobId)}
                      disabled={replayMutation.isPending}
                    >
                      <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                      Replay Job
                    </Button>
                  </div>
                ) : null}
                <AnalysisJobDetailPanel jobId={selectedJobId} />
              </div>
            ) : (
              <Card className="p-6">
                <EmptyState
                  title="Select an analysis job"
                  description="Choose any job from the table to inspect target commit SHAs and extracted evidence."
                />
              </Card>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
