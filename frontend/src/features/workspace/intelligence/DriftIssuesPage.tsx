import * as React from "react";
import { useQuery } from "@tanstack/react-query";
import { RefreshCw } from "lucide-react";
import { Link, useParams } from "react-router-dom";
import { describeError } from "@/api/client/problem";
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
import {
  driftFilterSchema,
  type DriftFilterValues,
} from "@/features/workspace/intelligence/schemas";
import { formatDateTime, formatWorkflowLabel } from "@/lib/format";

/**
 * Drift issue list for one repository with evidence drill-down.
 * Requires DRIFT_READ in the active workspace; unknown or cross-tenant ids surface as an error state.
 */
export function DriftIssuesPage() {
  const { workspaceId = "", repositoryId = "" } = useParams<{
    workspaceId: string;
    repositoryId: string;
  }>();
  const { accessContext } = useAuth();
  const [filters, setFilters] = React.useState<DriftFilterValues>({});
  const [selectedId, setSelectedId] = React.useState("");
  const grant = accessContext?.workspaceGrants.find((g) => g.workspaceId === workspaceId);
  const canRead = Boolean(grant?.permissions.includes("DRIFT_READ"));

  const params = React.useMemo(() => ({ page: 0, size: 20, ...filters }), [filters]);
  const issuesQuery = useQuery({
    queryKey: queryKeys.driftIssues(repositoryId, params),
    queryFn: () => listDriftIssues(repositoryId, params),
    enabled: canRead && Boolean(repositoryId),
  });

  const setFilter = (patch: Partial<Record<keyof DriftFilterValues, string>>) => {
    const next = driftFilterSchema.parse({ ...filters, ...patch });
    setFilters(next);
    setSelectedId("");
  };

  if (!canRead) {
    return (
      <div className="space-y-4">
        <h1 className="text-xl font-semibold text-[var(--text-primary)]">Drift Issues</h1>
        <EmptyState
          title="Không có quyền xem drift issues"
          description="Cần quyền DRIFT_READ trong workspace này. Hãy liên hệ owner của tổ chức."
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
          <h1 className="text-xl font-semibold text-[var(--text-primary)]">Drift Issues</h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Tài liệu lệch so với mã nguồn của repository <span className="font-mono-meta">{repositoryId.slice(0, 8)}</span>.
          </p>
        </div>
        <Button size="sm" onClick={() => void issuesQuery.refetch()}>
          <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
          Refresh
        </Button>
      </div>

      <Card>
        <CardHeader className="flex-row flex-wrap items-center justify-between gap-3">
          <CardTitle>Issues ({issuesQuery.data?.totalElements ?? 0})</CardTitle>
          <div className="flex flex-wrap items-center gap-3">
            <div className="flex items-center gap-1.5">
              <Label htmlFor="drift-state-filter" className="text-xs">State</Label>
              <Select
                id="drift-state-filter"
                value={filters.state ?? ""}
                onChange={(e) => setFilter({ state: e.target.value as DriftIssueState | "" })}
                className="h-8 w-36 text-xs"
              >
                <option value="">All states</option>
                {["DETECTED", "ANALYZED", "SUGGESTED", "RESOLVED", "DISMISSED"].map((s) => (
                  <option key={s} value={s}>{formatWorkflowLabel(s)}</option>
                ))}
              </Select>
            </div>
            <div className="flex items-center gap-1.5">
              <Label htmlFor="drift-severity-filter" className="text-xs">Severity</Label>
              <Select
                id="drift-severity-filter"
                value={filters.severity ?? ""}
                onChange={(e) => setFilter({ severity: e.target.value as FindingSeverity | "" })}
                className="h-8 w-36 text-xs"
              >
                <option value="">All severities</option>
                {["LOW", "MEDIUM", "HIGH", "CRITICAL"].map((s) => (
                  <option key={s} value={s}>{formatWorkflowLabel(s)}</option>
                ))}
              </Select>
            </div>
            <div className="flex items-center gap-1.5">
              <Label htmlFor="drift-target-filter" className="text-xs">Target</Label>
              <Select
                id="drift-target-filter"
                value={filters.targetKind ?? ""}
                onChange={(e) => setFilter({ targetKind: e.target.value as AnalysisTargetKind | "" })}
                className="h-8 w-40 text-xs"
              >
                <option value="">All targets</option>
                <option value="PULL_REQUEST">Pull request</option>
                <option value="TRACKED_BRANCH">Tracked branch</option>
              </Select>
            </div>
          </div>
        </CardHeader>
        <CardContent>
          {issuesQuery.isLoading ? (
            <LoadingState label="Loading drift issues..." />
          ) : issuesQuery.isError ? (
            <ErrorState message={describeError(issuesQuery.error)} onRetry={() => void issuesQuery.refetch()} />
          ) : (issuesQuery.data?.items.length ?? 0) === 0 ? (
            <EmptyState
              title="Không có drift issue"
              description="Không có tài liệu nào lệch so với mã nguồn trong bộ lọc hiện tại."
            />
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Issue</TableHead>
                  <TableHead>Target</TableHead>
                  <TableHead>Classification</TableHead>
                  <TableHead>Severity</TableHead>
                  <TableHead>State</TableHead>
                  <TableHead>Last observed SHA</TableHead>
                  <TableHead>Observed</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {issuesQuery.data?.items.map((issue) => (
                  <TableRow
                    key={issue.driftIssueId}
                    onClick={() => setSelectedId(issue.driftIssueId)}
                    className={`cursor-pointer ${issue.driftIssueId === selectedId ? "bg-[var(--accent-tint)]" : ""}`}
                  >
                    <TableCell><CopyableId value={issue.driftIssueId} /></TableCell>
                    <TableCell className="font-mono-meta text-xs">
                      {formatWorkflowLabel(issue.targetKind)} · {issue.targetRef}
                    </TableCell>
                    <TableCell className="text-xs">
                      {issue.driftClassification ? formatWorkflowLabel(issue.driftClassification) : "—"}
                    </TableCell>
                    <TableCell><SeverityBadge issue={issue} /></TableCell>
                    <TableCell>
                      <Lozenge tone={stateTone(issue.state)}>{formatWorkflowLabel(issue.state)}</Lozenge>
                    </TableCell>
                    <TableCell><CopyableId value={issue.lastObservedSha} /></TableCell>
                    <TableCell className="text-xs text-[var(--text-secondary)]">
                      {formatDateTime(issue.lastObservedAt)}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      {selectedId ? <DriftIssueDetailPanel driftIssueId={selectedId} /> : null}
    </div>
  );
}
