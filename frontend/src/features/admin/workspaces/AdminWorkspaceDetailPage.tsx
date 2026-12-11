import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, RefreshCw, Shield, UserPlus } from "lucide-react";
import { useForm } from "react-hook-form";
import { Link, useParams } from "react-router-dom";
import { formatRoleLabel } from "@/api/authApi";
import { ApiProblemError, describeError, isEndpointNotImplemented } from "@/api/client/problem";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import { listTenantMembers, type TenantMembership } from "@/api/tenantAdminApi";
import {
  addWorkspaceMember,
  fetchWorkspaceDetails,
  fetchWorkspaceRoleCatalog,
  listWorkspaceMembers,
  listWorkspaces,
  replaceWorkspaceRoles,
  revokeWorkspaceMember,
  updateWorkspaceDetails,
  type WorkspaceMembership,
} from "@/api/workspaceAdminApi";
import { Card } from "@/components/ui/card";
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
  addWorkspaceMemberSchema,
  type AddWorkspaceMemberFormValues,
} from "@/features/admin/workspaces/schemas";
import { formatMemberLabel, shortId } from "@/lib/format";

const ROLE_CAPABILITY_DESCRIPTIONS: Record<string, string> = {
  TECHNICAL_LEAD: "Connect repositories and submit repository access requests for verification.",
  DEVELOPER: "Create and edit documentation drafts and submit them for review.",
  STAFF: "Review submitted drafts, leave comments, and pass or return reviews.",
  MANAGER: "Perform final approvals and publish verified documentation.",
};

/**
 * Workspace administration detail view for one-way member onboarding and optimistic role assignment.
 */
export function AdminWorkspaceDetailPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const tenantId = accessContext?.tenantId ?? "";

  const [addOpen, setAddOpen] = React.useState(false);
  const [manualMode, setManualMode] = React.useState(false);
  const [addError, setAddError] = React.useState<string | null>(null);

  const [editingMember, setEditingMember] = React.useState<WorkspaceMembership | null>(null);
  const [selectedRoles, setSelectedRoles] = React.useState<string[]>([]);
  const [editingVersion, setEditingVersion] = React.useState<number>(0);
  const [roleError, setRoleError] = React.useState<string | null>(null);
  const [roleConflictStale, setRoleConflictStale] = React.useState(false);

  const [memberToRevoke, setMemberToRevoke] = React.useState<WorkspaceMembership | null>(null);
  const [pageNotice, setPageNotice] = React.useState<string | null>(null);
  const [pageError, setPageError] = React.useState<string | null>(null);
  const [settingsOpen, setSettingsOpen] = React.useState(false);
  const [wsNameInput, setWsNameInput] = React.useState("");
  const [wsStatusInput, setWsStatusInput] = React.useState<"ACTIVE" | "ARCHIVED">("ACTIVE");
  const [wsSettingsNotice, setWsSettingsNotice] = React.useState<string | null>(null);
  const [wsSettingsError, setWsSettingsError] = React.useState<string | null>(null);

  const workspacesQuery = useQuery({
    queryKey: queryKeys.workspaces(tenantId, 0, 100),
    queryFn: () => listWorkspaces(tenantId, 0, 100),
    enabled: Boolean(tenantId),
  });

  const wsDetailsQuery = useQuery({
    queryKey: queryKeys.workspaceDetails(workspaceId),
    queryFn: ({ signal }) => fetchWorkspaceDetails(workspaceId, signal),
    enabled: Boolean(workspaceId && settingsOpen),
    retry: false,
  });

  const wsSettingsMutation = useMutation({
    mutationFn: () =>
      updateWorkspaceDetails(workspaceId, {
        name: wsNameInput.trim(),
        status: wsStatusInput,
      }),
    onMutate: () => {
      setWsSettingsNotice(null);
      setWsSettingsError(null);
    },
    onSuccess: async (updated) => {
      queryClient.setQueryData(queryKeys.workspaceDetails(workspaceId), updated);
      setWsSettingsNotice("Workspace settings updated.");
      await queryClient.invalidateQueries({ queryKey: queryKeys.workspaces(tenantId) });
    },
    onError: (err) => {
      setWsSettingsError(
        isEndpointNotImplemented(err)
          ? "Workspace settings updates are not enabled in this environment yet."
          : describeError(err),
      );
    },
  });

  const membersQuery = useQuery({
    queryKey: queryKeys.workspaceMembers(tenantId, workspaceId),
    queryFn: () => listWorkspaceMembers(tenantId, workspaceId),
    enabled: Boolean(tenantId && workspaceId),
  });

  const tenantMembersQuery = useQuery({
    queryKey: queryKeys.tenantMembers(tenantId),
    queryFn: () => listTenantMembers(tenantId),
    enabled: Boolean(tenantId),
  });

  const roleCatalogQuery = useQuery({
    queryKey: queryKeys.workspaceRoles(tenantId, workspaceId),
    queryFn: () => fetchWorkspaceRoleCatalog(tenantId, workspaceId),
    enabled: Boolean(tenantId && workspaceId),
  });

  const addForm = useForm<AddWorkspaceMemberFormValues>({
    resolver: zodResolver(addWorkspaceMemberSchema),
    defaultValues: { tenantMembershipId: "" },
  });

  const workspaceMembers = membersQuery.data ?? [];
  const activeTenantMembers = (tenantMembersQuery.data ?? []).filter(
    (member) => member.status === "ACTIVE",
  );
  const existingTenantMembershipIds = new Set(
    workspaceMembers.map((member) => member.tenantMembershipId),
  );
  const availableTenantMembers: TenantMembership[] = activeTenantMembers.filter(
    (member) => !existingTenantMembershipIds.has(member.membershipId),
  );

  const openAddDialog = () => {
    setAddError(null);
    const shouldDefaultManual = availableTenantMembers.length === 0;
    setManualMode(shouldDefaultManual);
    addForm.reset({
      tenantMembershipId: shouldDefaultManual ? "" : availableTenantMembers[0].membershipId,
    });
    setAddOpen(true);
  };

  const addMutation = useMutation({
    mutationFn: (values: AddWorkspaceMemberFormValues) =>
      addWorkspaceMember(tenantId, workspaceId, values.tenantMembershipId.trim()),
    onMutate: () => {
      setAddError(null);
      setPageNotice(null);
      setPageError(null);
    },
    onSuccess: async () => {
      setAddOpen(false);
      addForm.reset();
      await Promise.all([
        queryClient.invalidateQueries({
          queryKey: queryKeys.workspaceMembers(tenantId, workspaceId),
        }),
        refreshAccessContext(),
      ]);
      setPageNotice("Member added to workspace. Assign roles below to enable permissions.");
    },
    onError: async (error) => {
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
      setAddError(describeError(error));
    },
  });

  const openEditRolesDialog = (member: WorkspaceMembership) => {
    setEditingMember(member);
    setSelectedRoles([...member.roleCodes]);
    setEditingVersion(member.roleSetVersion);
    setRoleError(null);
    setRoleConflictStale(false);
  };

  const replaceRolesMutation = useMutation({
    mutationFn: () => {
      if (!editingMember) {
        throw new Error("No member selected");
      }
      return replaceWorkspaceRoles(
        tenantId,
        workspaceId,
        editingMember.workspaceMembershipId,
        selectedRoles,
        editingVersion,
      );
    },
    onMutate: () => {
      setRoleError(null);
      setRoleConflictStale(false);
      setPageNotice(null);
      setPageError(null);
    },
    onSuccess: async () => {
      setEditingMember(null);
      await Promise.all([
        queryClient.invalidateQueries({
          queryKey: queryKeys.workspaceMembers(tenantId, workspaceId),
        }),
        refreshAccessContext(),
      ]);
      setPageNotice("Workspace roles updated.");
    },
    onError: async (error) => {
      if (
        error instanceof ApiProblemError &&
        (error.status === 412 || error.code === "ROLE_SET_CHANGED")
      ) {
        setRoleConflictStale(true);
        setRoleError(
          "Roles were updated elsewhere. Reload the latest roles below before saving your changes.",
        );
        await queryClient.invalidateQueries({
          queryKey: queryKeys.workspaceMembers(tenantId, workspaceId),
        });
        return;
      }
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
      setRoleError(describeError(error));
    },
  });

  const reloadLatestMemberRoles = async () => {
    const result = await membersQuery.refetch();
    const freshList = result.data ?? [];
    const freshMember = freshList.find(
      (item) => item.workspaceMembershipId === editingMember?.workspaceMembershipId,
    );
    if (freshMember) {
      setEditingMember(freshMember);
      setSelectedRoles([...freshMember.roleCodes]);
      setEditingVersion(freshMember.roleSetVersion);
      setRoleConflictStale(false);
      setRoleError(null);
    } else {
      setEditingMember(null);
      setPageError("This membership is no longer active in the workspace.");
    }
  };

  const revokeMutation = useMutation({
    mutationFn: (membershipId: string) =>
      revokeWorkspaceMember(tenantId, workspaceId, membershipId),
    onMutate: () => {
      setPageError(null);
      setPageNotice(null);
    },
    onSuccess: async () => {
      setMemberToRevoke(null);
      await Promise.all([
        queryClient.invalidateQueries({
          queryKey: queryKeys.workspaceMembers(tenantId, workspaceId),
        }),
        refreshAccessContext(),
      ]);
      setPageNotice("Workspace membership removed.");
    },
    onError: async (error) => {
      setMemberToRevoke(null);
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
      setPageError(describeError(error));
    },
  });

  if (!accessContext || !tenantId || !workspaceId) {
    return null;
  }

  const workspaceMeta = workspacesQuery.data?.items.find(
    (item) => item.workspaceId === workspaceId,
  );
  const workspaceName = workspaceMeta?.name ?? `Workspace ${shortId(workspaceId)}`;
  const roleCatalog = roleCatalogQuery.data ?? [];
  const wsSettingsUnavailable =
    wsDetailsQuery.isError && isEndpointNotImplemented(wsDetailsQuery.error);

  React.useEffect(() => {
    if (wsDetailsQuery.data) {
      setWsNameInput(wsDetailsQuery.data.name);
      setWsStatusInput(wsDetailsQuery.data.status);
    } else if (workspaceMeta) {
      setWsNameInput(workspaceMeta.name);
      setWsStatusInput(workspaceMeta.status === "ARCHIVED" ? "ARCHIVED" : "ACTIVE");
    }
  }, [wsDetailsQuery.data, workspaceMeta]);

  const toggleRole = (role: string) => {
    setSelectedRoles((prev) =>
      prev.includes(role) ? prev.filter((item) => item !== role) : [...prev, role],
    );
  };

  return (
    <div>
      <div className="mb-3">
        <Link
          to="/admin/workspaces"
          className="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          Back to Workspaces
        </Link>
      </div>

      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <div className="flex flex-wrap items-center gap-2.5">
            <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
              {workspaceName}
            </h1>
            <CopyableId value={workspaceId} />
          </div>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Manage workspace members and their role assignments.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <Button
            size="sm"
            onClick={() => {
              void membersQuery.refetch();
              void tenantMembersQuery.refetch();
            }}
            disabled={membersQuery.isFetching}
          >
            <RefreshCw
              className={membersQuery.isFetching ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
              aria-hidden="true"
            />
            Refresh
          </Button>
          <Button variant="primary" size="sm" onClick={openAddDialog}>
            <UserPlus className="h-3.5 w-3.5" aria-hidden="true" />
            Add Member
          </Button>
          <Button size="sm" onClick={() => setSettingsOpen((prev) => !prev)}>
            {settingsOpen ? "Hide Settings" : "Workspace Settings"}
          </Button>
        </div>
      </div>

      {settingsOpen ? (
        <Card className="mb-5 space-y-4 p-5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">Workspace Settings</h2>
            <Lozenge tone={wsStatusInput === "ACTIVE" ? "success" : "neutral"}>
              {wsStatusInput}
            </Lozenge>
          </div>

          {wsSettingsUnavailable ? (
            <Alert variant="info">
              Workspace settings editing is not enabled in this environment yet. Current metadata is shown in read-only mode.
            </Alert>
          ) : wsDetailsQuery.isError ? (
            <Alert variant="danger">{describeError(wsDetailsQuery.error)}</Alert>
          ) : null}

          {wsSettingsError ? <Alert variant="danger">{wsSettingsError}</Alert> : null}
          {wsSettingsNotice ? <Alert variant="success">{wsSettingsNotice}</Alert> : null}

          <form
            className="grid max-w-2xl grid-cols-1 gap-3 sm:grid-cols-2"
            onSubmit={(event) => {
              event.preventDefault();
              if (!wsNameInput.trim()) {
                setWsSettingsError("Workspace name is required.");
                return;
              }
              wsSettingsMutation.mutate();
            }}
          >
            <div className="space-y-1">
              <Label htmlFor="admin-ws-name-input">Workspace Name</Label>
              <Input
                id="admin-ws-name-input"
                value={wsNameInput}
                onChange={(event) => setWsNameInput(event.target.value)}
                readOnly={wsSettingsUnavailable}
                disabled={wsSettingsMutation.isPending}
              />
            </div>
            <div className="space-y-1">
              <Label htmlFor="admin-ws-status-select">Status</Label>
              <Select
                id="admin-ws-status-select"
                value={wsStatusInput}
                onChange={(event) =>
                  setWsStatusInput(event.target.value as "ACTIVE" | "ARCHIVED")
                }
                disabled={wsSettingsUnavailable || wsSettingsMutation.isPending}
              >
                <option value="ACTIVE">Active</option>
                <option value="ARCHIVED">Archived</option>
              </Select>
            </div>
            <div className="sm:col-span-2">
              <Button
                type="submit"
                size="sm"
                variant="primary"
                disabled={wsSettingsUnavailable || wsDetailsQuery.isPending || wsSettingsMutation.isPending}
              >
                {wsSettingsMutation.isPending ? "Saving..." : "Save Workspace Settings"}
              </Button>
            </div>
          </form>
        </Card>
      ) : null}

      {pageNotice ? (
        <Alert variant="success" className="mb-4">
          {pageNotice}
        </Alert>
      ) : null}

      {pageError ? (
        <Alert variant="danger" className="mb-4">
          {pageError}
        </Alert>
      ) : null}

      {membersQuery.isLoading ? (
        <LoadingState label="Loading workspace members..." />
      ) : membersQuery.isError ? (
        <ErrorState
          message={describeError(membersQuery.error)}
          onRetry={() => void membersQuery.refetch()}
        />
      ) : workspaceMembers.length === 0 ? (
        <EmptyState
          title="No members in this workspace yet"
          description="Add an active organization member and assign roles so they can access this workspace."
          action={
            <Button variant="primary" size="sm" onClick={openAddDialog}>
              Add Member
            </Button>
          }
        />
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Member</TableHead>
              <TableHead>Workspace Membership ID</TableHead>
              <TableHead>Roles</TableHead>
              <TableHead>Version</TableHead>
              <TableHead className="text-right">Actions</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {workspaceMembers.map((member) => {
              const isSelf = member.identityId === accessContext.identityId;
              return (
                <TableRow key={member.workspaceMembershipId}>
                  <TableCell>
                    <div className="flex items-center gap-2 font-medium text-[var(--text-primary)]">
                      <span>{formatMemberLabel(member)}</span>
                      {isSelf ? <Lozenge>YOU</Lozenge> : null}
                    </div>
                  </TableCell>
                  <TableCell>
                    <CopyableId value={member.workspaceMembershipId} />
                  </TableCell>
                  <TableCell>
                    {member.roleCodes.length > 0 ? (
                      <div className="flex flex-wrap gap-1.5">
                        {member.roleCodes.map((role) => (
                          <Lozenge key={role} tone="accent">
                            {formatRoleLabel(role)}
                          </Lozenge>
                        ))}
                      </div>
                    ) : (
                      <span className="text-xs text-[var(--text-muted)]">No roles assigned</span>
                    )}
                  </TableCell>
                  <TableCell>
                    <span className="font-mono-meta text-[var(--text-secondary)]">
                      v{member.roleSetVersion}
                    </span>
                  </TableCell>
                  <TableCell className="text-right">
                    <div className="inline-flex items-center gap-1.5">
                      <Button size="sm" onClick={() => openEditRolesDialog(member)}>
                        <Shield className="h-3 w-3" aria-hidden="true" />
                        Edit Roles
                      </Button>
                      <Button
                        variant="dangerOutline"
                        size="sm"
                        disabled={revokeMutation.isPending}
                        onClick={() => setMemberToRevoke(member)}
                      >
                        Remove
                      </Button>
                    </div>
                  </TableCell>
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      )}

      <Dialog
        open={addOpen}
        onClose={() => setAddOpen(false)}
        title="Add Workspace Member"
        description="Grant an organization member access to this workspace."
      >
        <form
          onSubmit={addForm.handleSubmit((values) => addMutation.mutate(values))}
          className="space-y-4"
        >
          {addError ? <Alert variant="danger">{addError}</Alert> : null}

          <div className="flex items-center justify-between gap-2">
            <Label htmlFor="tenant-membership-input" className="mb-0">
              Organization Member
            </Label>
            {availableTenantMembers.length > 0 ? (
              <button
                type="button"
                className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                onClick={() => {
                  const nextManual = !manualMode;
                  setManualMode(nextManual);
                  addForm.setValue(
                    "tenantMembershipId",
                    nextManual ? "" : availableTenantMembers[0].membershipId,
                  );
                }}
              >
                {manualMode ? "Choose from list" : "Enter membership ID manually"}
              </button>
            ) : null}
          </div>

          {!manualMode && availableTenantMembers.length > 0 ? (
            <div>
              <Select
                id="tenant-membership-input"
                {...addForm.register("tenantMembershipId")}
              >
                {availableTenantMembers.map((tm) => (
                  <option key={tm.membershipId} value={tm.membershipId}>
                    {formatMemberLabel(tm)} ({shortId(tm.membershipId)})
                  </option>
                ))}
              </Select>
            </div>
          ) : (
            <div>
              <Input
                id="tenant-membership-input"
                placeholder="Organization Membership ID (UUID)"
                className="font-mono-meta"
                hasError={Boolean(addForm.formState.errors.tenantMembershipId)}
                {...addForm.register("tenantMembershipId")}
              />
              {availableTenantMembers.length === 0 ? (
                <p className="mt-1 text-xs text-[var(--text-muted)]">
                  All listed active members are already in this workspace, or enter a membership UUID directly.
                </p>
              ) : null}
            </div>
          )}

          {addForm.formState.errors.tenantMembershipId ? (
            <p className="text-xs text-[var(--danger-text)]">
              {addForm.formState.errors.tenantMembershipId.message}
            </p>
          ) : null}

          <div className="flex justify-end gap-2 pt-1">
            <Button onClick={() => setAddOpen(false)}>Cancel</Button>
            <Button type="submit" variant="primary" disabled={addMutation.isPending}>
              {addMutation.isPending ? "Adding..." : "Add Member"}
            </Button>
          </div>
        </form>
      </Dialog>

      <Dialog
        open={Boolean(editingMember)}
        onClose={() => setEditingMember(null)}
        title="Edit Workspace Roles"
        description={
          editingMember
            ? `Update role assignments for ${formatMemberLabel(editingMember)} (version ${editingVersion}).`
            : undefined
        }
        footer={
          <>
            <Button onClick={() => setEditingMember(null)}>Cancel</Button>
            {roleConflictStale ? (
              <Button
                variant="primary"
                disabled={membersQuery.isFetching}
                onClick={() => void reloadLatestMemberRoles()}
              >
                {membersQuery.isFetching ? "Reloading..." : "Reload latest roles"}
              </Button>
            ) : (
              <Button
                variant="primary"
                disabled={replaceRolesMutation.isPending || roleCatalogQuery.isLoading}
                onClick={() => replaceRolesMutation.mutate()}
              >
                {replaceRolesMutation.isPending ? "Saving..." : "Save Roles"}
              </Button>
            )}
          </>
        }
      >
        <div className="space-y-3">
          {roleError ? (
            <Alert variant={roleConflictStale ? "warning" : "danger"}>{roleError}</Alert>
          ) : null}

          {roleCatalogQuery.isLoading ? (
            <LoadingState label="Loading role catalog..." />
          ) : roleCatalogQuery.isError ? (
            <ErrorState
              message={describeError(roleCatalogQuery.error)}
              onRetry={() => void roleCatalogQuery.refetch()}
            />
          ) : (
            <div className="space-y-2">
              {roleCatalog.map((role) => {
                const checked = selectedRoles.includes(role);
                return (
                  <label
                    key={role}
                    className="flex cursor-pointer items-start gap-2.5 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-2.5 hover:bg-[var(--bg-subtle)]"
                  >
                    <input
                      type="checkbox"
                      checked={checked}
                      disabled={roleConflictStale || replaceRolesMutation.isPending}
                      onChange={() => toggleRole(role)}
                      className="mt-0.5 h-4 w-4 accent-[var(--accent-primary)]"
                    />
                    <div className="min-w-0 flex-1">
                      <div className="text-[13px] font-semibold text-[var(--text-primary)]">
                        {formatRoleLabel(role)}
                      </div>
                      <div className="text-xs text-[var(--text-secondary)]">
                        {ROLE_CAPABILITY_DESCRIPTIONS[role] ??
                          "Workspace-scoped permissions for this role."}
                      </div>
                    </div>
                  </label>
                );
              })}
            </div>
          )}
        </div>
      </Dialog>

      <Dialog
        open={Boolean(memberToRevoke)}
        onClose={() => setMemberToRevoke(null)}
        title="Remove Workspace Member"
        description="This removes the member's roles and access in this workspace."
        footer={
          <>
            <Button onClick={() => setMemberToRevoke(null)}>Cancel</Button>
            <Button
              variant="dangerOutline"
              disabled={revokeMutation.isPending}
              onClick={() => {
                if (memberToRevoke) {
                  revokeMutation.mutate(memberToRevoke.workspaceMembershipId);
                }
              }}
            >
              {revokeMutation.isPending ? "Removing..." : "Confirm Remove"}
            </Button>
          </>
        }
      >
        {memberToRevoke ? (
          <p className="text-[13px] text-[var(--text-secondary)]">
            Remove{" "}
            <strong className="font-semibold text-[var(--text-primary)]">
              {formatMemberLabel(memberToRevoke)}
            </strong>{" "}
            from <strong className="font-semibold text-[var(--text-primary)]">{workspaceName}</strong>?
          </p>
        ) : null}
      </Dialog>
    </div>
  );
}
