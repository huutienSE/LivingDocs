import * as React from "react";
import { useQuery } from "@tanstack/react-query";
import { RefreshCw } from "lucide-react";
import { Link, useParams } from "react-router-dom";
import { describeError } from "@/api/client/problem";
import { IN_FLIGHT_JOB_STATUSES, listAnalysisJobs } from "@/api/intelligenceApi";
import { queryKeys } from "@/api/queryKeys";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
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

/**
 * Analysis job progress view for one repository: real jobId, SHA and lifecycle status.
 * Requires ANALYSIS_READ in the active workspace; denied/unknown ids render without leaking existence.
 */
export function AnalysisJobsPage() {
  const { workspaceId = "", repositoryId = "" } = useParams<{
    workspaceId: string;
    repositoryId: string;
  }>();
  const { accessContext } = useAuth();
  const [selectedJobId, setSelectedJobId] = React.useState("");
  const grant = accessContext?.workspaceGrants.find((g) => g.workspaceId === workspaceId);
  const canRead = Boolean(grant?.permissions.includes("ANALYSIS_READ"));

  const params = { page: 0, size: 20 };
  const jobsQuery = useQuery({
    queryKey: queryKeys.analysisJobs(repositoryId, params),
    queryFn: () => listAnalysisJobs(repositoryId, params),
    enabled: canRead && Boolean(repositoryId),
    refetchInterval: (query) =>
      query.state.data?.items.some((job) => IN_FLIGHT_JOB_STATUSES.includes(job.status)) ? 5000 : false,
  });

  if (!canRead) {
    return (
      <div className="space-y-4">
        <h1 className="text-xl font-semibold text-[var(--text-primary)]">Analysis Jobs</h1>
        <EmptyState
          title="Không có quyền xem analysis jobs"
          description="Cần quyền ANALYSIS_READ trong workspace này. Hãy liên hệ owner của tổ chức."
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
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-xl font-semibold text-[var(--text-primary)]">Analysis Jobs</h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Tiến độ phân tích từ GitHub cho repository <span className="font-mono-meta">{repositoryId.slice(0, 8)}</span>.
          </p>
        </div>
        <Button size="sm" onClick={() => void jobsQuery.refetch()}>
          <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
          Refresh
        </Button>
      </div>

      <Card>
        <CardHeader>
          <CardTitle>Jobs ({jobsQuery.data?.totalElements ?? 0})</CardTitle>
        </CardHeader>
        <CardContent>
          {jobsQuery.isLoading ? (
            <LoadingState label="Loading analysis jobs..." />
          ) : jobsQuery.isError ? (
            <ErrorState message={describeError(jobsQuery.error)} onRetry={() => void jobsQuery.refetch()} />
          ) : (jobsQuery.data?.items.length ?? 0) === 0 ? (
            <EmptyState
              title="Chưa có analysis job"
              description="Job sẽ xuất hiện khi có thay đổi từ GitHub được xử lý cho repository này."
            />
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Job</TableHead>
                  <TableHead>Target</TableHead>
                  <TableHead>Target SHA</TableHead>
                  <TableHead>Status</TableHead>
                  <TableHead>Outcome</TableHead>
                  <TableHead>Created</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {jobsQuery.data?.items.map((job) => (
                  <TableRow
                    key={job.jobId}
                    onClick={() => setSelectedJobId(job.jobId)}
                    className={`cursor-pointer ${job.jobId === selectedJobId ? "bg-[var(--accent-tint)]" : ""}`}
                  >
                    <TableCell><CopyableId value={job.jobId} /></TableCell>
                    <TableCell className="font-mono-meta text-xs">
                      {formatWorkflowLabel(job.sourceBinding.targetKind)} · {job.sourceBinding.targetRef}
                    </TableCell>
                    <TableCell><CopyableId value={job.sourceBinding.targetSha} /></TableCell>
                    <TableCell>
                      <Lozenge tone={jobStatusTone(job.status)}>{formatWorkflowLabel(job.status)}</Lozenge>
                    </TableCell>
                    <TableCell className="text-xs">{outcomeLabel(job.overallOutcome)}</TableCell>
                    <TableCell className="text-xs text-[var(--text-secondary)]">
                      {formatDateTime(job.createdAt)}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      {selectedJobId ? <AnalysisJobDetailPanel jobId={selectedJobId} /> : null}
    </div>
  );
}
