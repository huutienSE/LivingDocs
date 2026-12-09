import { useParams } from "react-router-dom";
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

function statusTone(value: string): "success" | "pending" | "danger" | "neutral" {
  switch (value) {
    case "ACTIVE":
    case "VERIFIED":
      return "success";
    case "PENDING":
      return "pending";
    case "REVOKED":
      return "danger";
    default:
      return "neutral";
  }
}

/**
 * Workspace access overview displaying active roles, permissions, and linked repository grants.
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

  return (
    <div>
      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Workspace Overview
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Your roles, permissions, and repository status in{" "}
            <strong className="font-semibold text-[var(--text-primary)]">{workspaceLabel}</strong>.
          </p>
        </div>
        <span className="inline-flex h-[26px] items-center rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-2 text-xs text-[var(--text-secondary)]">
          Access active
        </span>
      </div>

      <div className="mb-4 grid grid-cols-1 gap-3.5 md:grid-cols-2">
        <Card className="p-4">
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

        <Card className="p-4">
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
                ? "ENABLED"
                : repo.status === "REVOKED"
                  ? "DISABLED"
                  : "PENDING";

              return (
                <TableRow key={repo.grantId}>
                  <TableCell className="font-mono-meta text-[var(--text-primary)]">
                    {repo.repositoryConnectionId}
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={statusTone(repo.status)}>{repo.status}</Lozenge>
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={statusTone(repo.verificationStatus)}>
                      {repo.verificationStatus}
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
      )}
    </div>
  );
}
