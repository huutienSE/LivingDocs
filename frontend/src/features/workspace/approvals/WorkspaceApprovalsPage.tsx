import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useQuery } from "@tanstack/react-query";
import { FolderOpen } from "lucide-react";
import { useForm } from "react-hook-form";
import { Link, useParams, useSearchParams } from "react-router-dom";
import { listApprovalQueue } from "@/api/approvalApi";
import { describeError } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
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
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { ApprovalDetailPanel } from "@/features/workspace/approvals/ApprovalDetailPanel";
import {
  openApprovalVersionSchema,
  type OpenApprovalVersionFormValues,
} from "@/features/workspace/approvals/schemas";
import { formatDateTime, formatWorkflowLabel, shortId, statusTone } from "@/lib/format";

/**
 * Manager Approval and Publishing queue & detail view scoped to verified MANAGER grants.
 */
export function WorkspaceApprovalsPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const [searchParams] = useSearchParams();
  const requestedVersionId = searchParams.get("versionId")?.trim() ?? "";
  const { accessContext } = useAuth();
  const [page, setPage] = React.useState(0);
  const [scopeCurrentOnly, setScopeCurrentOnly] = React.useState(true);
  const [selectedVersionId, setSelectedVersionId] = React.useState(requestedVersionId);

  const currentGrant = accessContext?.workspaceGrants.find((grant) => grant.workspaceId === workspaceId);
  const readableManagerGrants =
    accessContext?.workspaceGrants.filter(
      (grant) =>
        grant.roles.includes("MANAGER") &&
        (grant.permissions.includes("DOCUMENT_FINAL_APPROVE") ||
          grant.permissions.includes("DOCUMENT_PUBLISH")),
    ) ?? [];
  const canAccessQueue = readableManagerGrants.some(
    (grant) => !scopeCurrentOnly || grant.workspaceId === workspaceId,
  );

  const openVersionForm = useForm<OpenApprovalVersionFormValues>({
    resolver: zodResolver(openApprovalVersionSchema),
    defaultValues: { versionId: "" },
  });

  const queueQuery = useQuery({
    queryKey: queryKeys.approvalQueue(page, 20),
    queryFn: () => listApprovalQueue(page, 20),
    enabled: canAccessQueue,
  });

  const visibleItems = React.useMemo(() => {
    const items = queueQuery.data?.items ?? [];
    return scopeCurrentOnly && workspaceId
      ? items.filter((item) => item.workspaceId === workspaceId)
      : items;
  }, [queueQuery.data, scopeCurrentOnly, workspaceId]);

  React.useEffect(() => {
    setPage(0);
    if (requestedVersionId) {
      setSelectedVersionId(requestedVersionId);
      return;
    }
    setSelectedVersionId("");
  }, [workspaceId, requestedVersionId]);

  React.useEffect(() => {
    if (canAccessQueue && !selectedVersionId && visibleItems.length > 0) {
      setSelectedVersionId(visibleItems[0].versionId);
    }
  }, [canAccessQueue, visibleItems, selectedVersionId]);

  const selectedQueueItem = (queueQuery.data?.items ?? []).find(
    (item) => item.versionId === selectedVersionId,
  );
  const targetWorkspaceId = selectedQueueItem?.workspaceId ?? workspaceId;
  const targetGrant = readableManagerGrants.find(
    (grant) => grant.workspaceId === targetWorkspaceId,
  );
  const canDecide = Boolean(targetGrant?.permissions.includes("DOCUMENT_FINAL_APPROVE"));
  const canPublish = Boolean(targetGrant?.permissions.includes("DOCUMENT_PUBLISH"));

  if (!canAccessQueue) {
    const isManager = currentGrant?.roles.includes("MANAGER");
    return (
      <div className="space-y-4">
        <h1 className="text-xl font-semibold text-[var(--text-primary)]">Approvals</h1>
        <EmptyState
          title={isManager ? "Repository access required" : "Manager access required"}
          description={
            isManager
              ? "Ask your organization owner to verify your repository access for this workspace."
              : "Workspace managers with verified repository access can perform final approval in this workspace."
          }
        />
        <div className="flex flex-wrap items-center gap-3">
          {isManager ? (
            <Link
              to={`/workspaces/${workspaceId}/repositories`}
              className="text-sm font-medium text-[var(--accent-primary)] hover:underline"
            >
              View repository access
            </Link>
          ) : null}
          {readableManagerGrants.length > 0 ? (
            <Button size="sm" onClick={() => setScopeCurrentOnly(false)}>
              Show all approval workspaces
            </Button>
          ) : null}
        </div>
      </div>
    );
  }

  const totalPages = queueQuery.data?.totalPages ?? 0;

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-xl font-semibold text-[var(--text-primary)]">Approvals</h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Perform final approval, return drafts that need revision, and publish approved documentation versions.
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
          <CardTitle>Approval Queue ({visibleItems.length})</CardTitle>

          <div className="flex flex-wrap items-center gap-3">
            <label className="inline-flex cursor-pointer items-center gap-1.5 text-xs text-[var(--text-secondary)]">
              <input
                type="checkbox"
                checked={scopeCurrentOnly}
                onChange={(e) => setScopeCurrentOnly(e.target.checked)}
              />
              Current workspace only
            </label>
          </div>
        </CardHeader>

        <CardContent className="space-y-4">
          {queueQuery.isLoading ? (
            <LoadingState label="Loading approval queue..." />
          ) : queueQuery.isError ? (
            <ErrorState
              message={describeError(queueQuery.error)}
              onRetry={() => void queueQuery.refetch()}
            />
          ) : visibleItems.length === 0 ? (
            <EmptyState
              title="No versions awaiting manager approval"
              description="Versions passed by Staff Review inside your approval scope will appear here."
            />
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Document</TableHead>
                  <TableHead>Version</TableHead>
                  <TableHead>Stage</TableHead>
                  <TableHead>Source SHA</TableHead>
                  <TableHead>Passed by Staff</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {visibleItems.map((item) => {
                  const selected = item.versionId === selectedVersionId;
                  return (
                    <TableRow
                      key={item.versionId}
                      onClick={() => setSelectedVersionId(item.versionId)}
                      className={`cursor-pointer ${selected ? "bg-[var(--bg-selected)]" : ""}`}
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
                        {item.sourceSha ? (
                          <CopyableId value={item.sourceSha} />
                        ) : (
                          <span className="font-mono-meta text-xs text-[var(--text-muted)]">
                            {shortId(item.versionId)}
                          </span>
                        )}
                      </TableCell>
                      <TableCell className="text-xs text-[var(--text-secondary)]">
                        {formatDateTime(item.staffPassedAt)}
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          )}

          {totalPages > 1 ? (
            <div className="flex items-center justify-between border-t border-[var(--border-hairline)] pt-3 text-xs text-[var(--text-secondary)]">
              <span>
                Page {page + 1} of {totalPages}
              </span>
              <div className="flex items-center gap-2">
                <Button
                  size="sm"
                  disabled={page === 0 || queueQuery.isFetching}
                  onClick={() => setPage((prev) => Math.max(0, prev - 1))}
                >
                  Previous
                </Button>
                <Button
                  size="sm"
                  disabled={page + 1 >= totalPages || queueQuery.isFetching}
                  onClick={() => setPage((prev) => prev + 1)}
                >
                  Next
                </Button>
              </div>
            </div>
          ) : null}
        </CardContent>
      </Card>

      {selectedVersionId ? (
        <ApprovalDetailPanel
          versionId={selectedVersionId}
          canDecide={canDecide}
          canPublish={canPublish}
        />
      ) : null}
    </div>
  );
}
