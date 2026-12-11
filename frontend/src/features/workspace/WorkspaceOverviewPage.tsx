import { ArrowRight, FileText, GitBranch, MessageSquare, ShieldCheck } from "lucide-react";
import { Link, useParams } from "react-router-dom";
import {
  formatGrantReason,
  formatPermissionLabel,
  formatRoleLabel,
} from "@/api/authApi";
import { useAuth } from "@/auth/AuthProvider";
import { EmptyState } from "@/components/shared/EmptyState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Card } from "@/components/ui/card";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { formatWorkspaceLabel } from "@/layouts/WorkspaceShell";
import { formatStatusLabel, statusTone } from "@/lib/format";

/**
 * Workspace access overview displaying roles, permissions, quick actions, and repository grants.
 */
export function WorkspaceOverviewPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const { accessContext } = useAuth();

  const grant = accessContext?.workspaceGrants.find(
    (item) => item.workspaceId === workspaceId,
  );

  if (!grant) {
    return null;
  }

  const workspaceLabel = formatWorkspaceLabel(workspaceId, grant.workspaceName);
  const repositories = grant.repositoryGrantStatuses ?? [];
  const activeRepoCount = repositories.filter((repo) => repo.effective).length;

  return (
    <div className="space-y-5">
      <div className="flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Workspace Overview
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Your roles, permissions, and repository status in{" "}
            <strong className="font-semibold text-[var(--text-primary)]">{workspaceLabel}</strong>.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Lozenge tone="success">Access active</Lozenge>
          <Link
            to={`/workspaces/${workspaceId}/documents`}
            className="inline-flex h-7 items-center gap-1 rounded-[4px] border border-[var(--accent-primary)] bg-[var(--accent-primary)] px-2.5 text-xs font-medium text-white no-underline hover:bg-[var(--accent-hover)]"
          >
            Open Documents
          </Link>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Workspace Roles</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <ShieldCheck className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="mt-2 text-2xl font-bold tabular-nums text-[var(--text-primary)]">
            {grant.roles.length}
          </div>
          <p className="mt-1 text-xs text-[var(--text-secondary)]">
            {grant.roles.map(formatRoleLabel).join(", ") || "No roles"}
          </p>
        </Card>

        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Permissions</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <FileText className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="mt-2 text-2xl font-bold tabular-nums text-[var(--text-primary)]">
            {grant.permissions.length}
          </div>
          <p className="mt-1 text-xs text-[var(--text-secondary)]">
            Effective scoped capabilities
          </p>
        </Card>

        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Linked Repositories</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <GitBranch className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="mt-2 text-2xl font-bold tabular-nums text-[var(--text-primary)]">
            {repositories.length}
          </div>
          <p className="mt-1 text-xs text-[var(--text-secondary)]">
            {activeRepoCount} active and verified
          </p>
        </Card>

        <Card className="p-5">
          <div className="flex items-center justify-between text-xs font-semibold text-[var(--text-secondary)]">
            <span>Governance Queue</span>
            <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <MessageSquare className="h-4 w-4" aria-hidden="true" />
            </span>
          </div>
          <div className="mt-2 flex flex-col gap-1.5 text-xs font-medium">
            <Link
              to={`/workspaces/${workspaceId}/review`}
              className="inline-flex items-center justify-between text-[var(--accent-primary)] hover:underline"
            >
              <span>Open Staff Review</span>
              <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
            <Link
              to={`/workspaces/${workspaceId}/drift-issues`}
              className="inline-flex items-center justify-between text-[var(--accent-primary)] hover:underline"
            >
              <span>Drift &amp; Code Map</span>
              <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
          </div>
        </Card>
      </div>

      <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
        <Card className="p-5">
          <h2 className="mb-2.5 text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
            Your Roles
          </h2>
          <div className="flex flex-wrap gap-1.5">
            {grant.roles.map((role) => (
              <Lozenge key={role} tone="accent">
                {formatRoleLabel(role)}
              </Lozenge>
            ))}
          </div>
          <p className="mt-2.5 text-xs text-[var(--text-secondary)]">
            Roles apply only within the selected workspace.
          </p>
        </Card>

        <Card className="p-5">
          <h2 className="mb-2.5 text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
            Permissions
          </h2>
          <div className="flex flex-wrap gap-1.5">
            {grant.permissions.map((permission) => (
              <Lozenge key={permission}>{formatPermissionLabel(permission)}</Lozenge>
            ))}
          </div>
          <p className="mt-2.5 text-xs text-[var(--text-secondary)]">
            Document actions activate once a linked repository is verified.
          </p>
        </Card>
      </div>

      <div>
        <div className="mb-2.5 flex items-center justify-between">
          <h2 className="text-sm font-semibold text-[var(--text-primary)]">Linked Repositories</h2>
          <span className="text-xs text-[var(--text-muted)]">
            {repositories.length} {repositories.length === 1 ? "repository" : "repositories"}
          </span>
        </div>

        {repositories.length === 0 ? (
          <EmptyState
            title="No repositories linked yet"
            description="Request repository access or ask an organization owner to verify a connection for this workspace."
          />
        ) : (
          <div className="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Repository</TableHead>
                  <TableHead>Connection</TableHead>
                  <TableHead>Verification</TableHead>
                  <TableHead>Access</TableHead>
                  <TableHead>Note</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {repositories.map((repo) => {
                  const accessTone = repo.effective
                    ? "success"
                    : repo.status === "REVOKED"
                      ? "danger"
                      : "pending";
                  const accessLabel = repo.effective
                    ? "Enabled"
                    : repo.status === "REVOKED"
                      ? "Disabled"
                      : "Pending";

                  return (
                    <TableRow key={repo.grantId}>
                      <TableCell className="font-mono-meta text-[var(--text-primary)]">
                        {repo.repositoryConnectionId}
                      </TableCell>
                      <TableCell>
                        <Lozenge tone={statusTone(repo.status)}>
                          {formatStatusLabel(repo.status)}
                        </Lozenge>
                      </TableCell>
                      <TableCell>
                        <Lozenge tone={statusTone(repo.verificationStatus)}>
                          {formatStatusLabel(repo.verificationStatus)}
                        </Lozenge>
                      </TableCell>
                      <TableCell>
                        <Lozenge tone={accessTone}>{accessLabel}</Lozenge>
                      </TableCell>
                      <TableCell className="text-[var(--text-secondary)]">
                        {formatGrantReason(
                          repo.status,
                          repo.verificationStatus,
                          repo.effective,
                          repo.effectiveReason,
                        )}
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          </div>
        )}
      </div>
    </div>
  );
}
