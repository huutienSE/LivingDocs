import { CheckSquare, ChevronRight, Folder, LayoutGrid, Users } from "lucide-react";
import { Link, NavLink, Outlet, useNavigate } from "react-router-dom";
import { canReadPlatformQueue, PLATFORM_QUEUE_ROUTE, useAuth } from "@/auth/AuthProvider";
import { BrandMark } from "@/components/shared/BrandMark";
import { Lozenge } from "@/components/shared/Lozenge";
import { Button } from "@/components/ui/button";
import { Separator } from "@/components/ui/separator";
import { useOrganizationGrants } from "@/features/admin/grants/useOrganizationGrants";
import { SignOutButton } from "@/features/auth/SignOutButton";
import { cn } from "@/lib/utils";

const ADMIN_NAV_ITEMS = [
  { to: "/admin", label: "Overview", Icon: LayoutGrid, end: true },
  { to: "/admin/grants", label: "Access Queue", Icon: CheckSquare, end: false },
  { to: "/admin/workspaces", label: "Workspaces", Icon: Folder, end: false },
  { to: "/admin/members", label: "Members", Icon: Users, end: false },
];

/**
 * Organization Owner administrative shell with fixed sidebar and workspace switcher.
 */
export function TenantOwnerShell() {
  const navigate = useNavigate();
  const { accessContext } = useAuth();
  const { pendingCount, incomplete } = useOrganizationGrants(accessContext?.tenantId ?? "");

  const firstWorkspaceId = accessContext?.workspaceGrants[0]?.workspaceId;
  const tenantLabel = accessContext?.tenantName?.trim() || "Organization";

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-surface)]">
      <header className="flex h-12 shrink-0 items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-5">
        <div className="flex items-center gap-3">
          <BrandMark />
          <Separator orientation="vertical" />
          <Lozenge tone="accent">Owner</Lozenge>
          <span className="font-mono-meta text-[var(--text-secondary)]">{tenantLabel}</span>
        </div>

        <div className="flex items-center gap-2">
          {firstWorkspaceId ? (
            <Button size="sm" onClick={() => navigate(`/workspaces/${firstWorkspaceId}`)}>
              Open Workspace
              <ChevronRight className="h-3.5 w-3.5" aria-hidden="true" />
            </Button>
          ) : null}
          {canReadPlatformQueue(accessContext) && <Link to={PLATFORM_QUEUE_ROUTE}>Platform Admin</Link>}
          <SignOutButton />
        </div>
      </header>

      <div className="flex flex-1 min-h-0">
        <aside className="flex w-60 shrink-0 flex-col justify-between border-r border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-3.5">
          <div>
            <div className="px-2 pb-1 pt-1.5 text-[11px] font-semibold uppercase tracking-[0.04em] text-[var(--text-muted)]">
              Administration
            </div>
            <nav aria-label="Organization navigation" className="flex flex-col gap-0.5">
              {ADMIN_NAV_ITEMS.map(({ to, label, Icon, end }) => (
                <NavLink
                  key={to}
                  to={to}
                  end={end}
                  className={({ isActive }) =>
                    cn(
                      "flex items-center justify-between gap-2 rounded-[4px] border px-2.5 py-[7px] text-[13px] no-underline",
                      isActive
                        ? "border-[var(--border-default)] bg-[var(--bg-surface)] font-semibold text-[var(--text-primary)]"
                        : "border-transparent font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-subtle)] hover:text-[var(--text-primary)]",
                    )
                  }
                >
                  <span className="flex items-center gap-2">
                    <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                    <span>{label}</span>
                  </span>
                  {to === "/admin/grants" && !incomplete && pendingCount > 0 ? (
                    <span className="font-mono-meta rounded-[3px] border border-[var(--pending-border)] bg-[var(--pending-bg)] px-1.5 text-[11px] font-semibold text-[var(--pending-text)]">
                      {pendingCount}
                    </span>
                  ) : null}
                </NavLink>
              ))}
            </nav>
          </div>

          <div className="border-t border-[var(--border-hairline)] pt-3 text-xs text-[var(--text-muted)]">
            Organization Admin
          </div>
        </aside>

        <main className="min-w-0 flex-1 bg-[var(--bg-surface)] px-7 py-5">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
