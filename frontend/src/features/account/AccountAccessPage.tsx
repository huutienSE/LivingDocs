import * as React from "react";
import { Building2, Folder, ShieldCheck } from "lucide-react";
import { Link } from "react-router-dom";
import {
  formatGrantReason,
  formatPermissionLabel,
  formatRoleLabel,
} from "@/api/authApi";
import { useAuth } from "@/auth/AuthProvider";
import { EmptyState } from "@/components/shared/EmptyState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Card } from "@/components/ui/card";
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
import { formatWorkspaceLabel } from "@/layouts/WorkspaceShell";
import { formatStatusLabel, statusTone } from "@/lib/format";

/**
 * Filterable 3-tier access explorer covering Platform, Organization, and Workspace permissions.
 */
export function AccountAccessPage() {
  const { accessContext } = useAuth();
  const [filterText, setFilterText] = React.useState("");

  if (!accessContext) {
    return null;
  }

  const query = filterText.trim().toLowerCase();
  const platformRoles = accessContext.platformAuthority?.roles ?? [];
  const platformPermissions = accessContext.platformAuthority?.permissions ?? [];

  const matches = (...values: string[]) =>
    !query || values.some((value) => value.toLowerCase().includes(query));

  const showPlatform =
    (platformRoles.length > 0 || platformPermissions.length > 0) &&
    matches(
      "platform",
      ...platformRoles.map(formatRoleLabel),
      ...platformPermissions.map(formatPermissionLabel),
    );

  const showOrganization =
    Boolean(accessContext.tenantId) &&
    matches(
      "organization",
      accessContext.tenantName ?? "",
      ...accessContext.tenantRoles.map(formatRoleLabel),
      ...accessContext.tenantPermissions.map(formatPermissionLabel),
    );

  const filteredWorkspaces = accessContext.workspaceGrants.filter((grant) =>
    matches(
      formatWorkspaceLabel(grant.workspaceId, grant.workspaceName),
      grant.workspaceId,
      ...grant.roles.map(formatRoleLabel),
      ...grant.permissions.map(formatPermissionLabel),
      ...grant.repositoryGrantStatuses.map((repo) => repo.repositoryConnectionId),
    ),
  );

  return (
    <div className="space-y-4">
      <div className="flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-end">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
            Access, Roles &amp; Repository Grants
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Inspect effective roles, permissions, and verified repository grants across every layer.
          </p>
        </div>
        <div className="w-full sm:w-64">
          <Label htmlFor="account-access-filter" className="sr-only">
            Filter workspaces or permissions
          </Label>
          <Input
            id="account-access-filter"
            type="search"
            value={filterText}
            onChange={(event) => setFilterText(event.target.value)}
            placeholder="Filter workspace or permission..."
          />
        </div>
      </div>

      {!showPlatform && !showOrganization && filteredWorkspaces.length === 0 ? (
        <EmptyState
          title="No matching access records"
          description="Try clearing the filter or refresh your access snapshot from the header."
        />
      ) : null}

      {showPlatform ? (
        <Card className="p-5">
          <div className="mb-2.5 flex items-center justify-between gap-2">
            <h2 className="flex items-center gap-2 text-sm font-semibold text-[var(--text-primary)]">
              <ShieldCheck className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
              Platform Authority
            </h2>
            <div className="flex flex-wrap gap-1.5">
              {platformRoles.map((role) => (
                <Lozenge key={role} tone="accent">
                  {formatRoleLabel(role)}
                </Lozenge>
              ))}
            </div>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {platformPermissions.map((permission) => (
              <Lozenge key={permission}>{formatPermissionLabel(permission)}</Lozenge>
            ))}
          </div>
        </Card>
      ) : null}

      {showOrganization ? (
        <Card className="p-5">
          <div className="mb-2.5 flex items-center justify-between gap-2">
            <h2 className="flex items-center gap-2 text-sm font-semibold text-[var(--text-primary)]">
              <Building2 className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
              {accessContext.tenantName?.trim() || "Organization"}
            </h2>
            <div className="flex flex-wrap gap-1.5">
              {accessContext.tenantRoles.map((role) => (
                <Lozenge key={role} tone="accent">
                  {formatRoleLabel(role)}
                </Lozenge>
              ))}
            </div>
          </div>
          <div className="flex flex-wrap gap-1.5">
            {accessContext.tenantPermissions.length > 0 ? (
              accessContext.tenantPermissions.map((permission) => (
                <Lozenge key={permission}>{formatPermissionLabel(permission)}</Lozenge>
              ))
            ) : (
              <span className="text-xs text-[var(--text-muted)]">No organization-wide permissions</span>
            )}
          </div>
        </Card>
      ) : null}

      {filteredWorkspaces.map((grant) => (
        <Card key={grant.workspaceId} className="p-5">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2 border-b border-[var(--border-hairline)] pb-2.5">
            <div className="flex flex-wrap items-center gap-2">
              <Folder className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
              <strong className="text-sm text-[var(--text-primary)]">
                {formatWorkspaceLabel(grant.workspaceId, grant.workspaceName)}
              </strong>
              {grant.roles.map((role) => (
                <Lozenge key={role} tone="accent">
                  {formatRoleLabel(role)}
                </Lozenge>
              ))}
            </div>
            <Link
              to={`/workspaces/${grant.workspaceId}`}
              className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
            >
              Open Workspace
            </Link>
          </div>

          <div className="mb-3 flex flex-wrap gap-1.5">
            {grant.permissions.map((permission) => (
              <Lozenge key={permission}>{formatPermissionLabel(permission)}</Lozenge>
            ))}
          </div>

          {grant.repositoryGrantStatuses.length > 0 ? (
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
                  {grant.repositoryGrantStatuses.map((repo) => (
                    <TableRow key={repo.grantId}>
                      <TableCell className="font-mono-meta">{repo.repositoryConnectionId}</TableCell>
                      <TableCell>
                        <Lozenge tone={statusTone(repo.status)}>{formatStatusLabel(repo.status)}</Lozenge>
                      </TableCell>
                      <TableCell>
                        <Lozenge tone={statusTone(repo.verificationStatus)}>
                          {formatStatusLabel(repo.verificationStatus)}
                        </Lozenge>
                      </TableCell>
                      <TableCell>
                        <Lozenge tone={repo.effective ? "success" : "pending"}>
                          {repo.effective ? "Enabled" : "Pending"}
                        </Lozenge>
                      </TableCell>
                      <TableCell className="text-xs text-[var(--text-secondary)]">
                        {formatGrantReason(
                          repo.status,
                          repo.verificationStatus,
                          repo.effective,
                          repo.effectiveReason,
                        )}
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </div>
          ) : (
            <p className="text-xs text-[var(--text-muted)]">No repository grants attached to this workspace.</p>
          )}
        </Card>
      ))}
    </div>
  );
}
