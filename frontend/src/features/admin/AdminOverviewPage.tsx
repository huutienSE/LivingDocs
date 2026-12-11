import * as React from "react";
import { ArrowRight, CheckSquare, Folder, RefreshCw, Users } from "lucide-react";
import { Link } from "react-router-dom";
import { formatPermissionLabel, formatRoleLabel } from "@/api/authApi";
import { describeError } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";

/**
 * Organization Owner landing overview showing live scoped authorization details.
 */
export function AdminOverviewPage() {
  const { accessContext, refreshAccessContext, isRefreshingContext } = useAuth();
  const [refreshError, setRefreshError] = React.useState<string | null>(null);

  if (!accessContext) {
    return null;
  }

  const handleRefresh = async () => {
    setRefreshError(null);
    try {
      await refreshAccessContext();
    } catch (error) {
      setRefreshError(describeError(error));
    }
  };

  return (
    <div>
      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Organization Overview
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Manage organization access, workspaces, and repository approvals from this console.
          </p>
        </div>
        <Button size="sm" onClick={handleRefresh} disabled={isRefreshingContext}>
          <RefreshCw
            className={isRefreshingContext ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
            aria-hidden="true"
          />
          {isRefreshingContext ? "Refreshing..." : "Refresh"}
        </Button>
      </div>

      {refreshError ? (
        <Alert variant="danger" className="mb-4">
          {refreshError}
        </Alert>
      ) : null}

      <div className="mb-4 grid grid-cols-1 gap-3 sm:grid-cols-3">
        <Card className="p-3.5">
          <div className="text-xs font-medium text-[var(--text-secondary)]">Organization</div>
          <div className="font-mono-meta mt-1.5 break-all text-[var(--text-primary)]">
            {accessContext.tenantName?.trim() || "Organization"}
          </div>
        </Card>
        <Card className="p-3.5">
          <div className="text-xs font-medium text-[var(--text-secondary)]">Account</div>
          <div className="font-mono-meta mt-1.5 break-all text-[var(--text-primary)]">
            {accessContext.email || accessContext.identityId}
          </div>
        </Card>
        <Card className="p-3.5">
          <div className="text-xs font-medium text-[var(--text-secondary)]">Assigned Workspaces</div>
          <div className="mt-1 text-xl font-semibold text-[var(--text-primary)]">
            {accessContext.workspaceGrants.length}
          </div>
        </Card>
      </div>

      <div className="mb-4 grid grid-cols-1 gap-3.5 md:grid-cols-2">
        <Card className="p-4">
          <h2 className="mb-2.5 text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
            Organization Roles
          </h2>
          <div className="flex flex-wrap gap-1.5">
            {accessContext.tenantRoles.map((role) => (
              <Lozenge key={role} tone="accent">
                {formatRoleLabel(role)}
              </Lozenge>
            ))}
          </div>
        </Card>

        <Card className="p-4">
          <h2 className="mb-2.5 text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
            Permissions
          </h2>
          <div className="flex flex-wrap gap-1.5">
            {accessContext.tenantPermissions.length > 0 ? (
              accessContext.tenantPermissions.map((permission) => (
                <Lozenge key={permission}>{formatPermissionLabel(permission)}</Lozenge>
              ))
            ) : (
              <span className="text-[13px] text-[var(--text-muted)]">No extra permissions</span>
            )}
          </div>
        </Card>
      </div>

      <Card className="p-4">
        <h2 className="mb-2.5 text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
          Quick Actions
        </h2>
        <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
          <Link
            to="/admin/grants"
            className="flex items-center justify-between rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-2.5 text-[13px] font-medium text-[var(--text-primary)] no-underline hover:bg-[var(--bg-subtle)]"
          >
            <span className="flex items-center gap-2">
              <CheckSquare className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
              Access Queue
            </span>
            <ArrowRight className="h-3.5 w-3.5 text-[var(--text-muted)]" aria-hidden="true" />
          </Link>
          <Link
            to="/admin/workspaces"
            className="flex items-center justify-between rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-2.5 text-[13px] font-medium text-[var(--text-primary)] no-underline hover:bg-[var(--bg-subtle)]"
          >
            <span className="flex items-center gap-2">
              <Folder className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
              Workspaces
            </span>
            <ArrowRight className="h-3.5 w-3.5 text-[var(--text-muted)]" aria-hidden="true" />
          </Link>
          <Link
            to="/admin/members"
            className="flex items-center justify-between rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-2.5 text-[13px] font-medium text-[var(--text-primary)] no-underline hover:bg-[var(--bg-subtle)]"
          >
            <span className="flex items-center gap-2">
              <Users className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
              Members
            </span>
            <ArrowRight className="h-3.5 w-3.5 text-[var(--text-muted)]" aria-hidden="true" />
          </Link>
        </div>
      </Card>
    </div>
  );
}
