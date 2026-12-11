import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowRight, Building2, Folder, KeyRound, ShieldCheck, User } from "lucide-react";
import { Link } from "react-router-dom";
import {
  fetchUserProfile,
  formatRoleLabel,
  updateUserProfile,
} from "@/api/authApi";
import { describeError, isEndpointNotImplemented } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import { useAuth } from "@/auth/AuthProvider";
import { resolvePlatformHome } from "@/auth/platformAccess";
import { CopyableId } from "@/components/shared/CopyableId";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { formatWorkspaceLabel } from "@/layouts/WorkspaceShell";

/**
 * Identity Hub overview combining personal identity metrics, editable profile details,
 * and quick links across all accessible spaces.
 */
export function AccountOverviewPage() {
  const { accessContext } = useAuth();
  const queryClient = useQueryClient();
  const [displayName, setDisplayName] = React.useState("");
  const [saveMessage, setSaveMessage] = React.useState<string | null>(null);
  const [saveError, setSaveError] = React.useState<string | null>(null);

  const identityId = accessContext?.identityId ?? "";
  const profileQuery = useQuery({
    queryKey: queryKeys.userProfile(identityId),
    queryFn: ({ signal }) => fetchUserProfile(signal),
    enabled: Boolean(identityId),
    retry: false,
  });

  const isCandidateUnavailable =
    profileQuery.isError && isEndpointNotImplemented(profileQuery.error);

  React.useEffect(() => {
    if (profileQuery.data) {
      setDisplayName(profileQuery.data.displayName ?? "");
    } else if (accessContext && !displayName) {
      setDisplayName(accessContext.email?.split("@")[0] ?? "");
    }
  }, [profileQuery.data, accessContext]);

  const updateMutation = useMutation({
    mutationFn: (nextName: string) => updateUserProfile(nextName),
    onMutate: () => {
      setSaveMessage(null);
      setSaveError(null);
    },
    onSuccess: (updated) => {
      queryClient.setQueryData(queryKeys.userProfile(identityId), updated);
      setDisplayName(updated.displayName ?? "");
      setSaveMessage("Profile updated.");
    },
    onError: (error) => {
      setSaveError(describeError(error));
    },
  });

  if (!accessContext) {
    return null;
  }

  const platformHome = resolvePlatformHome(accessContext);
  const isTenantOwner = accessContext.tenantRoles.includes("TENANT_OWNER");
  const emailLabel = profileQuery.data?.email || accessContext.email || "Signed-in account";
  const allRolesCount = new Set([
    ...accessContext.tenantRoles,
    ...(accessContext.platformAuthority?.roles ?? []),
    ...accessContext.workspaceGrants.flatMap((grant) => grant.roles),
  ]).size;

  const handleSubmit = (event: React.FormEvent) => {
    event.preventDefault();
    const trimmed = displayName.trim();
    if (!trimmed) {
      setSaveError("Display name is required.");
      return;
    }
    if (trimmed.length > 120) {
      setSaveError("Display name must be 120 characters or fewer.");
      return;
    }
    updateMutation.mutate(trimmed);
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
            Profile &amp; Overview
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Manage your profile identity, verify account details, and jump directly to your workspaces.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <Lozenge tone="success">Active</Lozenge>
        </div>
      </div>

      <Card className="p-5">
        <div className="flex flex-col justify-between gap-3 sm:flex-row sm:items-center">
          <div className="flex items-center gap-3">
            <span
              aria-hidden="true"
              className="grid h-11 w-11 shrink-0 place-items-center rounded-[6px] bg-[var(--accent-primary)] text-base font-bold text-white"
            >
              {(displayName.trim() || emailLabel).slice(0, 2).toUpperCase()}
            </span>
            <div>
              <div className="flex flex-wrap items-center gap-2">
                <strong className="text-[15px] text-[var(--text-primary)]">
                  {displayName.trim() || emailLabel}
                </strong>
                {accessContext.platformAuthority?.roles.map((role) => (
                  <Lozenge key={role} tone="accent">
                    {formatRoleLabel(role)}
                  </Lozenge>
                ))}
              </div>
              <div className="mt-0.5 text-[13px] text-[var(--text-secondary)]">{emailLabel}</div>
            </div>
          </div>
          <div className="flex items-center gap-2 text-xs text-[var(--text-secondary)]">
            <span>Account ID:</span>
            <CopyableId value={accessContext.identityId} />
          </div>
        </div>
      </Card>

      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Organization</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <Building2 className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="mt-2 text-base font-semibold text-[var(--text-primary)]">
            {accessContext.tenantName?.trim() || (accessContext.tenantId ? "Assigned" : "Unassigned")}
          </div>
        </Card>
        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Workspaces</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <Folder className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="mt-2 text-xl font-bold tabular-nums text-[var(--text-primary)]">
            {accessContext.workspaceGrants.length}
          </div>
        </Card>
        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Distinct Roles</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <ShieldCheck className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="mt-2 text-xl font-bold tabular-nums text-[var(--text-primary)]">
            {allRolesCount}
          </div>
        </Card>
        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Access Revision</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <KeyRound className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="font-mono-meta mt-2 text-sm font-semibold tabular-nums text-[var(--text-primary)]">
            v{accessContext.authzRevision}
          </div>
        </Card>
      </div>

      <Card className="p-5">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="flex items-center gap-2 text-sm font-semibold text-[var(--text-primary)]">
              <User className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
              Profile Details
            </h2>
            <p className="mt-0.5 text-xs text-[var(--text-secondary)]">
              Display name shown in document authorship, review queues, and member directories.
            </p>
          </div>
        </div>

        {isCandidateUnavailable ? (
          <Alert variant="info" className="mb-3">
            Profile editing is not enabled in this environment yet. Account email and ID remain visible in read-only mode.
          </Alert>
        ) : profileQuery.isError ? (
          <Alert variant="danger" className="mb-3">
            {describeError(profileQuery.error)}
          </Alert>
        ) : null}

        {saveError ? (
          <Alert variant="danger" className="mb-3">
            {saveError}
          </Alert>
        ) : null}
        {saveMessage ? (
          <Alert variant="success" className="mb-3">
            {saveMessage}
          </Alert>
        ) : null}

        <form onSubmit={handleSubmit} className="grid max-w-2xl grid-cols-1 gap-3 sm:grid-cols-2">
          <div className="space-y-1.5">
            <Label htmlFor="account-display-name">Display name</Label>
            <Input
              id="account-display-name"
              value={displayName}
              onChange={(event) => setDisplayName(event.target.value)}
              readOnly={isCandidateUnavailable}
              disabled={updateMutation.isPending}
              maxLength={120}
              placeholder="Your display name"
            />
          </div>
          <div className="space-y-1.5">
            <Label htmlFor="account-email">Email</Label>
            <Input id="account-email" value={emailLabel} readOnly />
          </div>
          <div className="sm:col-span-2">
            <Button
              type="submit"
              variant="primary"
              size="sm"
              disabled={isCandidateUnavailable || profileQuery.isPending || updateMutation.isPending}
            >
              {updateMutation.isPending ? "Saving..." : "Save profile"}
            </Button>
          </div>
        </form>
      </Card>

      <div>
        <h2 className="mb-2.5 text-xs font-semibold uppercase tracking-[0.04em] text-[var(--text-secondary)]">
          Accessible Spaces
        </h2>
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3">
          {platformHome ? (
            <Card className="flex items-center justify-between gap-3 p-5">
              <div>
                <div className="flex items-center gap-2">
                  <ShieldCheck className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
                  <strong className="text-sm text-[var(--text-primary)]">Platform Console</strong>
                  <Lozenge tone="accent">Platform Admin</Lozenge>
                </div>
                <p className="mt-1 text-xs text-[var(--text-secondary)]">
                  Govern requests, organizations, accounts, and platform audit logs.
                </p>
              </div>
              <Link
                to={platformHome}
                className="inline-flex h-7 shrink-0 items-center gap-1 rounded-[4px] border border-[var(--accent-primary)] bg-[var(--accent-primary)] px-2.5 text-xs font-medium text-white no-underline hover:bg-[var(--accent-hover)]"
              >
                Open <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </Card>
          ) : null}

          {isTenantOwner ? (
            <Card className="flex items-center justify-between gap-3 p-5">
              <div>
                <div className="flex items-center gap-2">
                  <Building2 className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
                  <strong className="text-sm text-[var(--text-primary)]">
                    {accessContext.tenantName?.trim() || "Organization"}
                  </strong>
                  <Lozenge tone="accent">Owner</Lozenge>
                </div>
                <p className="mt-1 text-xs text-[var(--text-secondary)]">
                  Manage workspaces, members, organization settings, and access grants.
                </p>
              </div>
              <Link
                to="/admin"
                className="inline-flex h-7 shrink-0 items-center gap-1 rounded-[4px] border border-[var(--accent-primary)] bg-[var(--accent-primary)] px-2.5 text-xs font-medium text-white no-underline hover:bg-[var(--accent-hover)]"
              >
                Open <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </Card>
          ) : null}

          {accessContext.workspaceGrants.map((grant) => (
            <Card key={grant.workspaceId} className="flex items-center justify-between gap-3 p-5">
              <div>
                <div className="flex items-center gap-2">
                  <Folder className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
                  <strong className="text-sm text-[var(--text-primary)]">
                    {formatWorkspaceLabel(grant.workspaceId, grant.workspaceName)}
                  </strong>
                  <Lozenge tone="success">Workspace</Lozenge>
                </div>
                <p className="mt-1 text-xs text-[var(--text-secondary)]">
                  {grant.roles.map(formatRoleLabel).join(", ") || "Workspace member"}
                </p>
              </div>
              <Link
                to={`/workspaces/${grant.workspaceId}`}
                className="inline-flex h-7 shrink-0 items-center gap-1 rounded-[4px] border border-[var(--accent-primary)] bg-[var(--accent-primary)] px-2.5 text-xs font-medium text-white no-underline hover:bg-[var(--accent-hover)]"
              >
                Open <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
              </Link>
            </Card>
          ))}
        </div>
      </div>
    </div>
  );
}
