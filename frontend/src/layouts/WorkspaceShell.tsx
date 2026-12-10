import * as React from "react";
import {
  FileText,
  GitBranch,
  Info,
  MessageSquare,
  RefreshCw,
  Shield,
} from "lucide-react";
import { Link, NavLink, Outlet, useNavigate, useParams } from "react-router-dom";
import { canReadPlatformQueue, PLATFORM_QUEUE_ROUTE, useAuth } from "@/auth/AuthProvider";
import { BrandMark } from "@/components/shared/BrandMark";
import { Button } from "@/components/ui/button";
import { Select } from "@/components/ui/select";
import { Separator } from "@/components/ui/separator";
import { SignOutButton } from "@/features/auth/SignOutButton";
import { cn } from "@/lib/utils";

/**
 * Formats a workspace UUID into a concise label until Workspace metadata names are loaded.
 */
export function formatWorkspaceLabel(workspaceId: string, workspaceName?: string): string {
  return workspaceName?.trim() || `Workspace ${workspaceId.slice(0, 8)}`;
}

/**
 * Authenticated Workspace shell with switcher dropdown and dual-role navigation back to Admin.
 */
export function WorkspaceShell() {
  const navigate = useNavigate();
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const { accessContext, refreshAccessContext, isRefreshingContext } = useAuth();

  const workspaceGrants = accessContext?.workspaceGrants ?? [];
  const isTenantOwner = Boolean(accessContext?.tenantRoles.includes("TENANT_OWNER"));
  const workspaceLabel = formatWorkspaceLabel(
    workspaceId, workspaceGrants.find((grant) => grant.workspaceId === workspaceId)?.workspaceName,
  );

  const navItems = React.useMemo(
    () => [
      { to: `/workspaces/${workspaceId}`, label: "Overview", Icon: Info, end: true },
      { to: `/workspaces/${workspaceId}/documents`, label: "Documents", Icon: FileText, end: false },
      {
        to: `/workspaces/${workspaceId}/review`,
        label: "Staff Review",
        Icon: MessageSquare,
        end: false,
      },
      { to: `/workspaces/${workspaceId}/approvals`, label: "Approvals", Icon: Shield, end: false },
      {
        to: `/workspaces/${workspaceId}/repositories`,
        label: "Repositories",
        Icon: GitBranch,
        end: false,
      },
    ],
    [workspaceId],
  );

  const handleWorkspaceChange = (event: React.ChangeEvent<HTMLSelectElement>) => {
    const nextId = event.target.value;
    if (nextId && nextId !== workspaceId) {
      navigate(`/workspaces/${nextId}`);
    }
  };

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-surface)]">
      <header className="flex h-12 shrink-0 items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-5">
        <div className="flex items-center gap-3">
          <BrandMark />
          <Separator orientation="vertical" />
          <span className="text-[13px] font-semibold text-[var(--text-primary)]">Workspace</span>
          <span className="inline-flex h-[26px] items-center rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-2 text-xs text-[var(--text-secondary)]">
            {workspaceLabel}
          </span>
        </div>

        <div className="flex items-center gap-2">
          {isTenantOwner ? (
            <Button size="sm" onClick={() => navigate("/admin")}>
              Admin Console
            </Button>
          ) : null}
          <Button
            size="sm"
            onClick={() => void refreshAccessContext()}
            disabled={isRefreshingContext}
          >
            <RefreshCw
              className={isRefreshingContext ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
              aria-hidden="true"
            />
            {isRefreshingContext ? "Refreshing..." : "Refresh"}
          </Button>
          {canReadPlatformQueue(accessContext) && <Link to={PLATFORM_QUEUE_ROUTE}>Platform Admin</Link>}
          <SignOutButton />
        </div>
      </header>

      <div className="flex flex-1 min-h-0">
        <aside className="flex w-60 shrink-0 flex-col justify-between border-r border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-3.5">
          <div>
            <div className="mb-3">
              <label
                htmlFor="workspace-switcher"
                className="mb-1.5 block text-[11px] font-semibold uppercase tracking-[0.04em] text-[var(--text-muted)]"
              >
                Workspace
              </label>
              <Select
                id="workspace-switcher"
                value={workspaceId}
                onChange={handleWorkspaceChange}
              >
                {workspaceGrants.map((grant) => (
                  <option key={grant.workspaceId} value={grant.workspaceId}>
                    {formatWorkspaceLabel(grant.workspaceId, grant.workspaceName)}
                  </option>
                ))}
              </Select>
            </div>

            <div className="px-2 pb-1 pt-1.5 text-[11px] font-semibold uppercase tracking-[0.04em] text-[var(--text-muted)]">
              Navigation
            </div>
            <nav aria-label="Workspace navigation" className="flex flex-col gap-0.5">
              {navItems.map(({ to, label, Icon, end }) => (
                <NavLink
                  key={to}
                  to={to}
                  end={end}
                  className={({ isActive }) =>
                    cn(
                      "flex items-center gap-2 rounded-[4px] border px-2.5 py-[7px] text-[13px] no-underline",
                      isActive
                        ? "border-[var(--border-default)] bg-[var(--bg-surface)] font-semibold text-[var(--text-primary)]"
                        : "border-transparent font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-subtle)] hover:text-[var(--text-primary)]",
                    )
                  }
                >
                  <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  <span>{label}</span>
                </NavLink>
              ))}
            </nav>
          </div>

          <div className="border-t border-[var(--border-hairline)] pt-3 text-xs text-[var(--text-muted)]">
            {workspaceLabel}
          </div>
        </aside>

        <main className="min-w-0 flex-1 bg-[var(--bg-surface)] px-7 py-5">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
