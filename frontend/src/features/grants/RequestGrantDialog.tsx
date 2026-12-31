import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useForm } from "react-hook-form";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { describeError } from "@/api/client/problem";
import { getSessionConnections, subscribeSessionConnections } from "@/api/client/sessionConnections";
import { markGrantSelfRequested } from "@/api/client/selfRequestedGrants";
import {
  listAllWorkspaceRepositoryConnections,
  type WorkspaceRepositoryConnectionItem,
} from "@/api/githubIntegrationApi";
import { invalidateGrantLists, isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import { requestRepositoryGrant, type RepositoryGrant } from "@/api/repositoryGrantApi";
import { listWorkspaceMembers, type WorkspaceSummary } from "@/api/workspaceAdminApi";
import { useAuth } from "@/auth/AuthProvider";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Textarea } from "@/components/ui/textarea";
import { requestGrantSchema, type RequestGrantFormValues } from "@/features/grants/schemas";
import { formatMemberLabel, shortId } from "@/lib/format";

export interface RequestGrantDialogProps {
  open: boolean;
  onClose: () => void;
  tenantId: string;
  fixedWorkspaceId?: string;
  workspaces?: WorkspaceSummary[];
  isTenantOwner: boolean;
  inferredWorkspaceMembershipId?: string | null;
  initialRepositoryConnectionId?: string;
  onCreated?: (grant: RepositoryGrant) => void;
}

const EMPTY_WORKSPACES: WorkspaceSummary[] = [];

/**
 * Shared modal dialog for requesting PENDING repository access within a workspace.
 */
export function RequestGrantDialog({
  open,
  onClose,
  tenantId,
  fixedWorkspaceId,
  workspaces = EMPTY_WORKSPACES,
  isTenantOwner,
  inferredWorkspaceMembershipId,
  initialRepositoryConnectionId,
  onCreated,
}: RequestGrantDialogProps) {
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const [submitError, setSubmitError] = React.useState<string | null>(null);
  const [delegating, setDelegating] = React.useState(false);
  const [manualMemberMode, setManualMemberMode] = React.useState(false);
  const [manualRepoMode, setManualRepoMode] = React.useState(false);

  const idempotencyRef = React.useRef<{ signature: string; key: string } | null>(null);

  const firstWorkspaceId = workspaces[0]?.workspaceId ?? "";
  const defaultWorkspaceId = fixedWorkspaceId ?? firstWorkspaceId;

  const form = useForm<RequestGrantFormValues>({
    resolver: zodResolver(requestGrantSchema),
    defaultValues: {
      workspaceId: defaultWorkspaceId,
      workspaceMembershipId: inferredWorkspaceMembershipId ?? "",
      repositoryConnectionId: "",
      provenance: "",
    },
  });

  const { reset, getValues, setValue } = form;
  const watchedWorkspaceId = form.watch("workspaceId");
  const watchedProvenance = form.watch("provenance") ?? "";
  const activeWorkspaceId = fixedWorkspaceId ?? watchedWorkspaceId;
  const hasWorkspaceView = Boolean(
    accessContext?.workspaceGrants.some(
      (g) => g.workspaceId === activeWorkspaceId && g.permissions.includes("WORKSPACE_VIEW"),
    ),
  );

  const membersQuery = useQuery({
    queryKey: queryKeys.workspaceMembers(tenantId, activeWorkspaceId),
    queryFn: () => listWorkspaceMembers(tenantId, activeWorkspaceId),
    enabled: open && isTenantOwner && Boolean(tenantId && activeWorkspaceId),
  });

  const connectionsQuery = useQuery({
    queryKey: queryKeys.workspaceRepositoryConnections(activeWorkspaceId),
    queryFn: ({ signal }) => listAllWorkspaceRepositoryConnections(activeWorkspaceId, signal),
    enabled: open && Boolean(activeWorkspaceId) && hasWorkspaceView,
    retry: false,
  });

  const subscribeConnections = React.useCallback(
    (onStoreChange: () => void) => subscribeSessionConnections(onStoreChange),
    [],
  );
  const sessionConnections = React.useSyncExternalStore(
    subscribeConnections,
    () => getSessionConnections(activeWorkspaceId),
    () => getSessionConnections(""),
  );

  const availableRepos = React.useMemo<WorkspaceRepositoryConnectionItem[]>(() => {
    const serverItems = connectionsQuery.data ?? [];
    const seen = new Set(serverItems.map((item) => item.repositoryConnectionId));
    const extras = sessionConnections.filter((item) => !seen.has(item.repositoryConnectionId));
    return [...serverItems, ...extras];
  }, [connectionsQuery.data, sessionConnections]);

  React.useEffect(() => {
    if (!open) {
      return;
    }
    setSubmitError(null);
    idempotencyRef.current = null;
    const initialWorkspace = fixedWorkspaceId ?? firstWorkspaceId;
    setDelegating(false);
    setManualMemberMode(!isTenantOwner);
    setManualRepoMode(false);
    reset({
      workspaceId: initialWorkspace,
      workspaceMembershipId: !isTenantOwner ? (inferredWorkspaceMembershipId ?? "") : "",
      repositoryConnectionId: initialRepositoryConnectionId ?? "",
      provenance: "",
    });
  }, [
    open,
    fixedWorkspaceId,
    firstWorkspaceId,
    isTenantOwner,
    inferredWorkspaceMembershipId,
    initialRepositoryConnectionId,
    reset,
  ]);

  React.useEffect(() => {
    if (!open || !isTenantOwner || manualMemberMode) {
      return;
    }
    const members = membersQuery.data ?? [];
    if (members.length === 0) {
      return;
    }
    const current = getValues("workspaceMembershipId");
    const stillExists = members.some((m) => m.workspaceMembershipId === current);
    if (!stillExists) {
      setValue("workspaceMembershipId", members[0].workspaceMembershipId);
    }
  }, [open, isTenantOwner, manualMemberMode, membersQuery.data, getValues, setValue]);

  React.useEffect(() => {
    if (!open || manualRepoMode || availableRepos.length === 0) {
      return;
    }
    const current = getValues("repositoryConnectionId");
    if (current) {
      if (availableRepos.some((repo) => repo.repositoryConnectionId === current)) {
        return;
      }
      if (initialRepositoryConnectionId && current === initialRepositoryConnectionId) {
        if (!connectionsQuery.isLoading) {
          setManualRepoMode(true);
        }
        return;
      }
    }
    const preferred =
      availableRepos.find((repo) => repo.status === "ACTIVE") ?? availableRepos[0];
    setValue("repositoryConnectionId", preferred.repositoryConnectionId);
  }, [
    open,
    manualRepoMode,
    availableRepos,
    connectionsQuery.isLoading,
    initialRepositoryConnectionId,
    getValues,
    setValue,
  ]);

  const handleClose = () => {
    idempotencyRef.current = null;
    setSubmitError(null);
    onClose();
  };

  const requestMutation = useMutation({
    mutationFn: (values: RequestGrantFormValues) => {
      const targetWorkspaceId = fixedWorkspaceId ?? values.workspaceId.trim();
      const workspaceMembershipId = values.workspaceMembershipId.trim();
      const repositoryConnectionId = values.repositoryConnectionId.trim();
      const provenance = values.provenance.trim();

      const signature = `${targetWorkspaceId}|${workspaceMembershipId}|${repositoryConnectionId}|${provenance}`;
      if (!idempotencyRef.current || idempotencyRef.current.signature !== signature) {
        idempotencyRef.current = {
          signature,
          key: createIdempotencyKey(),
        };
      }

      return requestRepositoryGrant(
        tenantId,
        targetWorkspaceId,
        {
          workspaceMembershipId,
          repositoryConnectionId,
          provenance,
        },
        idempotencyRef.current.key,
      );
    },
    onMutate: () => {
      setSubmitError(null);
    },
    onSuccess: async (created) => {
      idempotencyRef.current = null;
      markGrantSelfRequested(created.grantId);
      await Promise.all([
        invalidateGrantLists(queryClient, tenantId, created.workspaceId),
        refreshAccessContext(),
      ]);
      onCreated?.(created);
      onClose();
    },
    onError: async (error) => {
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
      setSubmitError(describeError(error));
    },
  });

  const members = membersQuery.data ?? [];

  return (
    <Dialog
      open={open}
      onClose={handleClose}
      title="Request Repository Access"
      description={isTenantOwner
        ? "You cannot verify your own request. If you are the only owner, ask a Technical Lead to submit it instead."
        : "An organization owner must verify the request before access becomes effective."}
    >
      <form
        onSubmit={form.handleSubmit((values) => requestMutation.mutate(values))}
        className="space-y-4"
      >
        {submitError ? <Alert variant="danger">{submitError}</Alert> : null}

        {!fixedWorkspaceId ? (
          <div>
            <Label htmlFor="grant-workspace-id">Workspace</Label>
            <Select id="grant-workspace-id" {...form.register("workspaceId")}>
              {workspaces.length === 0 ? (
                <option value="">No workspaces available</option>
              ) : (
                workspaces.map((ws) => (
                  <option key={ws.workspaceId} value={ws.workspaceId}>
                    {ws.name}
                  </option>
                ))
              )}
            </Select>
            {form.formState.errors.workspaceId ? (
              <p className="mt-1 text-xs text-[var(--danger-text)]">
                {form.formState.errors.workspaceId.message}
              </p>
            ) : null}
          </div>
        ) : null}

        {!isTenantOwner && inferredWorkspaceMembershipId ? (
          <label className="flex items-center gap-2 text-sm">
            <input
              type="checkbox"
              checked={delegating}
              onChange={(event) => {
                const enabled = event.target.checked;
                setDelegating(enabled);
                setValue("workspaceMembershipId", enabled ? "" : inferredWorkspaceMembershipId, {
                  shouldValidate: !enabled,
                });
                form.clearErrors("workspaceMembershipId");
              }}
            />
            Request for another workspace member
          </label>
        ) : null}

        {!isTenantOwner && inferredWorkspaceMembershipId && !delegating ? (
          <input type="hidden" {...form.register("workspaceMembershipId")} />
        ) : (
          <div>
            <div className="mb-1.5 flex items-center justify-between gap-2">
              <Label htmlFor="grant-member-id" className="mb-0">
                Workspace Member
              </Label>
              {isTenantOwner && members.length > 0 ? (
                <button
                  type="button"
                  className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                  onClick={() => {
                    const nextManual = !manualMemberMode;
                    setManualMemberMode(nextManual);
                    form.setValue(
                      "workspaceMembershipId",
                      nextManual ? "" : members[0].workspaceMembershipId,
                    );
                  }}
                >
                  {manualMemberMode ? "Choose from list" : "Enter membership ID manually"}
                </button>
              ) : null}
            </div>

            {isTenantOwner && !manualMemberMode && members.length > 0 ? (
              <Select id="grant-member-id" {...form.register("workspaceMembershipId")}>
                {members.map((member) => (
                  <option key={member.workspaceMembershipId} value={member.workspaceMembershipId}>
                    {formatMemberLabel(member)} ({shortId(member.workspaceMembershipId)})
                  </option>
                ))}
              </Select>
            ) : (
              <div>
                <Input
                  id="grant-member-id"
                  placeholder="Workspace Membership ID (UUID)"
                  className="font-mono-meta"
                  hasError={Boolean(form.formState.errors.workspaceMembershipId)}
                  {...form.register("workspaceMembershipId")}
                />
                {!isTenantOwner ? (
                  <p className="mt-1 text-xs text-[var(--text-muted)]">
                    Enter the workspace membership ID for an active Developer, Staff member or Manager in this workspace. Ask the owner for the ID.
                  </p>
                ) : null}
              </div>
            )}

            {form.formState.errors.workspaceMembershipId ? (
              <p className="mt-1 text-xs text-[var(--danger-text)]">
                {form.formState.errors.workspaceMembershipId.message}
              </p>
            ) : null}
          </div>
        )}

        <div>
          <div className="mb-1.5 flex items-center justify-between gap-2">
            <Label htmlFor="grant-repo-id" className="mb-0">
              Repository Connection ID
            </Label>
            {availableRepos.length > 0 ? (
              <button
                type="button"
                className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                onClick={() => {
                  const nextManual = !manualRepoMode;
                  setManualRepoMode(nextManual);
                  const preferred =
                    availableRepos.find((repo) => repo.status === "ACTIVE") ?? availableRepos[0];
                  form.setValue(
                    "repositoryConnectionId",
                    nextManual ? "" : preferred.repositoryConnectionId,
                  );
                }}
              >
                {manualRepoMode ? "Choose from list" : "Enter connection ID manually"}
              </button>
            ) : null}
          </div>

          {!manualRepoMode && availableRepos.length > 0 ? (
            <Select id="grant-repo-id" {...form.register("repositoryConnectionId")}>
              {availableRepos.map((repo) => (
                <option key={repo.repositoryConnectionId} value={repo.repositoryConnectionId}>
                  {`${repo.repositoryFullName ?? shortId(repo.repositoryConnectionId)} (${shortId(repo.repositoryConnectionId)})${
                    repo.status !== "ACTIVE" ? ` · ${repo.status}` : ""
                  }`}
                </option>
              ))}
            </Select>
          ) : (
            <Input
              id="grant-repo-id"
              placeholder="Repository Connection UUID"
              className="font-mono-meta"
              hasError={Boolean(form.formState.errors.repositoryConnectionId)}
              {...form.register("repositoryConnectionId")}
            />
          )}
          {form.formState.errors.repositoryConnectionId ? (
            <p className="mt-1 text-xs text-[var(--danger-text)]">
              {form.formState.errors.repositoryConnectionId.message}
            </p>
          ) : null}
        </div>

        <div>
          <div className="mb-1.5 flex items-center justify-between">
            <Label htmlFor="grant-provenance" className="mb-0">
              Reason for Access
            </Label>
            <span className="text-[11px] text-[var(--text-muted)]">
              {watchedProvenance.trim().length} / 2000
            </span>
          </div>
          <Textarea
            id="grant-provenance"
            placeholder="Describe why access to this repository is needed (minimum 10 characters)..."
            hasError={Boolean(form.formState.errors.provenance)}
            {...form.register("provenance")}
          />
          {form.formState.errors.provenance ? (
            <p className="mt-1 text-xs text-[var(--danger-text)]">
              {form.formState.errors.provenance.message}
            </p>
          ) : (
            <p className="mt-1 text-xs text-[var(--text-muted)]">
              Minimum 10 characters. Pending requests do not grant access.
            </p>
          )}
        </div>

        <div className="flex justify-end gap-2 pt-1">
          <Button onClick={handleClose}>Cancel</Button>
          <Button type="submit" variant="primary" disabled={requestMutation.isPending}>
            {requestMutation.isPending ? "Submitting..." : "Submit Request"}
          </Button>
        </div>
      </form>
    </Dialog>
  );
}
