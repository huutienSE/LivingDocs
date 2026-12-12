import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useQuery } from "@tanstack/react-query";
import { FolderOpen } from "lucide-react";
import { useForm } from "react-hook-form";
import { Link, useParams, useSearchParams } from "react-router-dom";
import type { DriftSeverity } from "@/api/authoringApi";
import { describeError } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import { listReviewQueue } from "@/api/reviewApi";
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
import { ReviewDetailPanel } from "@/features/workspace/review/ReviewDetailPanel";
import { openVersionSchema, type OpenVersionFormValues } from "@/features/workspace/review/schemas";
import { formatDateTime, formatWorkflowLabel, shortId, statusTone } from "@/lib/format";

function driftTone(severity: DriftSeverity | null): "neutral" | "pending" | "danger" {
  switch (severity) {
    case "CRITICAL":
    case "HIGH":
      return "danger";
    case "MEDIUM":
      return "pending";
    default:
      return "neutral";
  }
}

/**
 * Staff Review queue and split-view inspector scoped to the active workspace or all granted workspaces.
 */
export function WorkspaceReviewPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const [searchParams] = useSearchParams();
  const requestedVersionId = searchParams.get("versionId")?.trim() ?? "";
  const { accessContext } = useAuth();
  const [scopeCurrentOnly, setScopeCurrentOnly] = React.useState(true);
  const [driftFilter, setDriftFilter] = React.useState<DriftSeverity | "">("");
  const [selectedVersionId, setSelectedVersionId] = React.useState<string>(requestedVersionId);
  const currentGrant = accessContext?.workspaceGrants.find((grant) => grant.workspaceId === workspaceId);
  const readableStaffGrants = accessContext?.workspaceGrants.filter(
    (grant) => grant.roles.includes("STAFF") &&
      grant.permissions.includes("WORKSPACE_VIEW") && grant.permissions.includes("DOCUMENT_READ"),
  ) ?? [];
  const canReadQueue = readableStaffGrants.some(
    (grant) => !scopeCurrentOnly || grant.workspaceId === workspaceId,
  );

  const openVersionForm = useForm<OpenVersionFormValues>({
    resolver: zodResolver(openVersionSchema),
    defaultValues: { versionId: "" },
  });

  const queueParams = React.useMemo(
    () => ({
      page: 0,
      size: 20,
      ...(scopeCurrentOnly && workspaceId ? { workspaceId } : {}),
      ...(driftFilter ? { driftSeverity: driftFilter } : {}),
    }),
    [scopeCurrentOnly, workspaceId, driftFilter],
  );

  const queueQuery = useQuery({
    queryKey: queryKeys.reviewQueue(queueParams),
    queryFn: () => listReviewQueue(queueParams),
    enabled: canReadQueue,
  });

  React.useEffect(() => {
    if (requestedVersionId) {
      setSelectedVersionId(requestedVersionId);
      return;
    }
    setSelectedVersionId("");
  }, [workspaceId, requestedVersionId]);

  React.useEffect(() => {
    const items = queueQuery.data?.items ?? [];
    if (canReadQueue && !selectedVersionId && items.length > 0) {
      setSelectedVersionId(items[0].versionId);
    }
  }, [canReadQueue, queueQuery.data, selectedVersionId]);

  const selectedQueueItem = queueQuery.data?.items.find(
    (item) => item.versionId === selectedVersionId,
  );
  const targetWorkspaceId = selectedQueueItem?.workspaceId ?? workspaceId;
  const canReview = readableStaffGrants.some(
    (grant) => grant.workspaceId === targetWorkspaceId && grant.permissions.includes("DOCUMENT_STAFF_REVIEW"),
  );

  if (!canReadQueue) {
    const isStaff = currentGrant?.roles.includes("STAFF");
    return (
      <div className="space-y-4">
        <h1 className="text-xl font-semibold text-[var(--text-primary)]">Staff Review</h1>
        <EmptyState
          title={isStaff ? "Repository access required" : "Staff access required"}
          description={isStaff
            ? "Ask your organization owner to verify your repository access for this workspace."
            : "Staff members with document access can review submitted versions in this workspace."}
        />
        <div className="flex flex-wrap items-center gap-3">
          {isStaff ? (
            <Link
              to={`/workspaces/${workspaceId}/repositories`}
              className="text-sm font-medium text-[var(--accent-primary)] hover:underline"
            >
              View repository access
            </Link>
          ) : null}
          {readableStaffGrants.length > 0 ? (
            <Button size="sm" onClick={() => setScopeCurrentOnly(false)}>Show all review workspaces</Button>
          ) : null}
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-xl font-semibold text-[var(--text-primary)]">Staff Review</h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Verify submitted draft changes against linked repository commits, confirm evidence, and record decisions.
          </p>
        </div>

        <form
          onSubmit={openVersionForm.handleSubmit((values) => {
            setSelectedVersionId(values.versionId);
            openVersionForm.reset();
          })}
          className="flex items-center gap-1.5"
          noValidate
        >
          <Input
            aria-label="Open version by ID"
            placeholder="Paste Version ID to inspect..."
            className="w-64 font-mono text-xs"
            {...openVersionForm.register("versionId")}
          />
          <Button type="submit">
            <FolderOpen className="h-3.5 w-3.5" aria-hidden="true" />
            Inspect
          </Button>
        </form>
      </div>

      {openVersionForm.formState.errors.versionId ? (
        <Alert variant="danger">{openVersionForm.formState.errors.versionId.message}</Alert>
      ) : null}

      <Card>
        <CardHeader className="flex-row flex-wrap items-center justify-between gap-3">
          <CardTitle>Review Queue ({queueQuery.data?.totalElements ?? 0})</CardTitle>

          <div className="flex flex-wrap items-center gap-3">
            <label className="inline-flex cursor-pointer items-center gap-1.5 text-xs text-[var(--text-secondary)]">
              <input
                type="checkbox"
                checked={scopeCurrentOnly}
                onChange={(e) => setScopeCurrentOnly(e.target.checked)}
              />
              Current workspace only
            </label>

            <div className="flex items-center gap-1.5">
              <Label htmlFor="drift-severity-filter" className="text-xs">
                Drift
              </Label>
              <Select
                id="drift-severity-filter"
                value={driftFilter}
                onChange={(e) => setDriftFilter(e.target.value as DriftSeverity | "")}
                className="h-8 w-36 text-xs"
              >
                <option value="">All severities</option>
                <option value="LOW">Low</option>
                <option value="MEDIUM">Medium</option>
                <option value="HIGH">High</option>
                <option value="CRITICAL">Critical</option>
              </Select>
            </div>
          </div>
        </CardHeader>

        <CardContent>
          {queueQuery.isLoading ? (
            <LoadingState label="Loading review queue..." />
          ) : queueQuery.isError ? (
            <ErrorState
              message={describeError(queueQuery.error)}
              onRetry={() => void queueQuery.refetch()}
            />
          ) : (queueQuery.data?.items.length ?? 0) === 0 ? (
            <EmptyState
              title="No submitted versions waiting for review"
              description="Versions submitted by authors inside your review scope will appear here."
            />
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Document</TableHead>
                  <TableHead>Version</TableHead>
                  <TableHead>Stage</TableHead>
                  <TableHead>Drift</TableHead>
                  <TableHead>Source SHA</TableHead>
                  <TableHead>Submitted</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {queueQuery.data?.items.map((item) => {
                  const selected = item.versionId === selectedVersionId;
                  return (
                    <TableRow
                      key={item.versionId}
                      onClick={() => setSelectedVersionId(item.versionId)}
                      className={`cursor-pointer ${
                        selected ? "bg-[var(--bg-selected)]" : ""
                      }`}
                    >
                      <TableCell className="font-medium text-[var(--text-primary)]">
                        {item.documentTitle}
                      </TableCell>
                      <TableCell>
                        <Lozenge mono tone="neutral">
                          v{item.versionNo}
                        </Lozenge>
                      </TableCell>
                      <TableCell>
                        <Lozenge tone={statusTone(item.reviewStage)}>
                          {formatWorkflowLabel(item.reviewStage)}
                        </Lozenge>
                      </TableCell>
                      <TableCell>
                        {item.driftSeverity ? (
                          <Lozenge tone={driftTone(item.driftSeverity)}>
                            {formatWorkflowLabel(item.driftSeverity)}
                          </Lozenge>
                        ) : (
                          "—"
                        )}
                      </TableCell>
                      <TableCell>
                        {item.sourceSha ? (
                          <CopyableId value={item.sourceSha} />
                        ) : (
                          <span className="font-mono-meta text-xs text-[var(--text-muted)]">
                            {shortId(item.versionId)}
                          </span>
                        )}
                      </TableCell>
                      <TableCell className="text-xs text-[var(--text-secondary)]">
                        {formatDateTime(item.submittedAt)}
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      {selectedVersionId ? (
        <ReviewDetailPanel versionId={selectedVersionId} canReview={canReview} />
      ) : null}
    </div>
  );
}
