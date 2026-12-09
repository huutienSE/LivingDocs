import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { FolderPlus, RefreshCw } from "lucide-react";
import { useForm } from "react-hook-form";
import { Link, useNavigate } from "react-router-dom";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { describeError } from "@/api/client/problem";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import { createWorkspace, listWorkspaces } from "@/api/workspaceAdminApi";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import {
  createWorkspaceSchema,
  type CreateWorkspaceFormValues,
} from "@/features/admin/workspaces/schemas";
import { formatDateTime, formatStatusLabel, statusTone } from "@/lib/format";

const PAGE_SIZE = 20;

/**
 * Organization workspace directory with paginated listing and idempotent creation.
 */
export function AdminWorkspacesPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const tenantId = accessContext?.tenantId ?? "";

  const [page, setPage] = React.useState(0);
  const [createOpen, setCreateOpen] = React.useState(false);
  const [successNotice, setSuccessNotice] = React.useState<string | null>(null);
  const [modalError, setModalError] = React.useState<string | null>(null);

  const idempotencyRef = React.useRef<{ payload: string; key: string } | null>(null);

  const workspacesQuery = useQuery({
    queryKey: queryKeys.workspaces(tenantId, page, PAGE_SIZE),
    queryFn: () => listWorkspaces(tenantId, page, PAGE_SIZE),
    enabled: Boolean(tenantId),
  });

  const createForm = useForm<CreateWorkspaceFormValues>({
    resolver: zodResolver(createWorkspaceSchema),
    defaultValues: { name: "" },
  });

  const closeCreateDialog = () => {
    setCreateOpen(false);
    setModalError(null);
    idempotencyRef.current = null;
    createForm.reset();
  };

  const createMutation = useMutation({
    mutationFn: (values: CreateWorkspaceFormValues) => {
      const normalized = values.name.trim();
      if (!idempotencyRef.current || idempotencyRef.current.payload !== normalized) {
        idempotencyRef.current = {
          payload: normalized,
          key: createIdempotencyKey(),
        };
      }
      return createWorkspace(tenantId, normalized, idempotencyRef.current.key);
    },
    onMutate: () => {
      setModalError(null);
      setSuccessNotice(null);
    },
    onSuccess: async (created) => {
      idempotencyRef.current = null;
      setCreateOpen(false);
      createForm.reset();
      await queryClient.invalidateQueries({ queryKey: queryKeys.workspaces(tenantId) });
      setSuccessNotice(`Workspace "${created.name}" is ready.`);
    },
    onError: async (error) => {
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
      setModalError(describeError(error));
    },
  });

  if (!accessContext || !tenantId) {
    return null;
  }

  const pageData = workspacesQuery.data;
  const items = pageData?.items ?? [];
  const totalElements = pageData?.totalElements ?? 0;
  const totalPages = Math.max(1, Math.ceil(totalElements / PAGE_SIZE));

  return (
    <div>
      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Workspaces
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Create workspaces and manage member access and roles.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Button
            size="sm"
            onClick={() => void workspacesQuery.refetch()}
            disabled={workspacesQuery.isFetching}
          >
            <RefreshCw
              className={workspacesQuery.isFetching ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
              aria-hidden="true"
            />
            Refresh
          </Button>
          <Button
            variant="primary"
            size="sm"
            onClick={() => {
              createForm.reset();
              setModalError(null);
              idempotencyRef.current = null;
              setCreateOpen(true);
            }}
          >
            <FolderPlus className="h-3.5 w-3.5" aria-hidden="true" />
            Create Workspace
          </Button>
        </div>
      </div>

      {successNotice ? (
        <Alert variant="success" className="mb-4">
          {successNotice}
        </Alert>
      ) : null}

      {workspacesQuery.isLoading ? (
        <LoadingState label="Loading workspaces..." />
      ) : workspacesQuery.isError ? (
        <ErrorState
          message={describeError(workspacesQuery.error)}
          onRetry={() => void workspacesQuery.refetch()}
        />
      ) : items.length === 0 ? (
        <EmptyState
          title="No workspaces yet"
          description="Create your first workspace to organize documentation, team roles, and repository access."
          action={
            <Button variant="primary" size="sm" onClick={() => setCreateOpen(true)}>
              Create Workspace
            </Button>
          }
        />
      ) : (
        <>
          <div className="mb-2.5 flex items-center justify-between text-xs text-[var(--text-secondary)]">
            <span>
              Total workspaces:{" "}
              <strong className="font-semibold text-[var(--text-primary)]">{totalElements}</strong>
            </span>
            {totalPages > 1 ? (
              <span>
                Page {page + 1} of {totalPages}
              </span>
            ) : null}
          </div>

          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Workspace</TableHead>
                <TableHead>Workspace ID</TableHead>
                <TableHead>Status</TableHead>
                <TableHead>Created</TableHead>
                <TableHead className="text-right">Actions</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {items.map((workspace) => (
                <TableRow key={workspace.workspaceId}>
                  <TableCell>
                    <Link
                      to={`/admin/workspaces/${workspace.workspaceId}`}
                      className="font-medium text-[var(--accent-primary)] hover:underline"
                    >
                      {workspace.name}
                    </Link>
                  </TableCell>
                  <TableCell>
                    <CopyableId value={workspace.workspaceId} />
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={statusTone(workspace.status)}>
                      {formatStatusLabel(workspace.status)}
                    </Lozenge>
                  </TableCell>
                  <TableCell className="text-[var(--text-secondary)]">
                    {formatDateTime(workspace.createdAt)}
                  </TableCell>
                  <TableCell className="text-right">
                    <Button
                      size="sm"
                      onClick={() => navigate(`/admin/workspaces/${workspace.workspaceId}`)}
                    >
                      Manage
                    </Button>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>

          {totalElements > PAGE_SIZE ? (
            <div className="mt-3 flex items-center justify-end gap-2">
              <Button
                size="sm"
                disabled={page === 0 || workspacesQuery.isFetching}
                onClick={() => setPage((prev) => Math.max(0, prev - 1))}
              >
                Previous
              </Button>
              <Button
                size="sm"
                disabled={page + 1 >= totalPages || workspacesQuery.isFetching}
                onClick={() => setPage((prev) => prev + 1)}
              >
                Next
              </Button>
            </div>
          ) : null}
        </>
      )}

      <Dialog
        open={createOpen}
        onClose={closeCreateDialog}
        title="Create Workspace"
        description="Set up a workspace for isolated documentation teams and repository access."
      >
        <form
          onSubmit={createForm.handleSubmit((values) => createMutation.mutate(values))}
          className="space-y-4"
        >
          {modalError ? <Alert variant="danger">{modalError}</Alert> : null}

          <div>
            <Label htmlFor="workspace-name">Workspace Name</Label>
            <Input
              id="workspace-name"
              placeholder="e.g. core-platform-docs"
              hasError={Boolean(createForm.formState.errors.name)}
              {...createForm.register("name")}
            />
            {createForm.formState.errors.name ? (
              <p className="mt-1 text-xs text-[var(--danger-text)]">
                {createForm.formState.errors.name.message}
              </p>
            ) : (
              <p className="mt-1 text-xs text-[var(--text-muted)]">
                Up to 255 characters. You can add organization members and assign roles next.
              </p>
            )}
          </div>

          <div className="flex justify-end gap-2 pt-1">
            <Button onClick={closeCreateDialog}>Cancel</Button>
            <Button type="submit" variant="primary" disabled={createMutation.isPending}>
              {createMutation.isPending ? "Creating..." : "Create Workspace"}
            </Button>
          </div>
        </form>
      </Dialog>
    </div>
  );
}
