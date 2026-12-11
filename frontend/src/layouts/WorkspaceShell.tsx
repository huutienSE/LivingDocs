import * as React from "react";
import {
  AlertTriangle,
  FileText,
  GitBranch,
  Info,
  Menu,
  MessageSquare,
  Play,
  Search,
  Shield,
} from "lucide-react";
import { NavLink, Outlet, useNavigate, useParams } from "react-router-dom";
import { useAuth } from "@/auth/AuthProvider";
import { PlatformEntryLink } from "@/layouts/PlatformEntryLink";
import { SidebarAccountMenu } from "@/layouts/SidebarAccountMenu";
import { BrandMark } from "@/components/shared/BrandMark";
import { Button } from "@/components/ui/button";
import { Select } from "@/components/ui/select";
import { Separator } from "@/components/ui/separator";
import { cn } from "@/lib/utils";

/**
 * Formats a workspace UUID into a concise label until Workspace metadata names are loaded.
 */
export function formatWorkspaceLabel(workspaceId: string, workspaceName?: string): string {
  return workspaceName?.trim() || `Workspace ${workspaceId.slice(0, 8)}`;
}

/**
 * Authenticated Workspace shell with switcher dropdown, responsive drawer, and cross-shell links.
 */
export function WorkspaceShell() {
  const navigate = useNavigate();
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const { accessContext } = useAuth();
  const [navOpen, setNavOpen] = React.useState(false);

  const workspaceGrants = accessContext?.workspaceGrants ?? [];
  const isTenantOwner = Boolean(accessContext?.tenantRoles.includes("TENANT_OWNER"));
  const currentGrant = workspaceGrants.find((grant) => grant.workspaceId === workspaceId);
  const workspaceLabel = formatWorkspaceLabel(workspaceId, currentGrant?.workspaceName);

  const navGroups = React.useMemo(
    () => [
      {
        heading: "Workspace",
        items: [
          { to: `/workspaces/${workspaceId}`, label: "Overview", Icon: Info, end: true },
          { to: `/workspaces/${workspaceId}/documents`, label: "Documents", Icon: FileText, end: false },
          { to: `/workspaces/${workspaceId}/knowledge`, label: "Knowledge Search", Icon: Search, end: false },
        ],
      },
      {
        heading: "Governance",
        items: [
          { to: `/workspaces/${workspaceId}/review`, label: "Staff Review", Icon: MessageSquare, end: false },
          { to: `/workspaces/${workspaceId}/approvals`, label: "Approvals", Icon: Shield, end: false },
        ],
      },
      {
        heading: "Source & Intelligence",
        items: [
          { to: `/workspaces/${workspaceId}/repositories`, label: "Repositories", Icon: GitBranch, end: false },
          { to: `/workspaces/${workspaceId}/analysis-jobs`, label: "Analysis Jobs", Icon: Play, end: false },
          { to: `/workspaces/${workspaceId}/drift-issues`, label: "Drift & Code Map", Icon: AlertTriangle, end: false },
        ],
      },
    ],
    [workspaceId],
  );

  const handleWorkspaceChange = (event: React.ChangeEvent<HTMLSelectElement>) => {
    const nextId = event.target.value;
    if (nextId && nextId !== workspaceId) {
      setNavOpen(false);
      navigate(`/workspaces/${nextId}`);
    }
  };

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)] lg:h-screen lg:overflow-hidden">
      <header className="flex min-h-[52px] shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-6 py-2.5">
        <div className="flex items-center gap-3">
          <BrandMark />
          <Separator orientation="vertical" />
          <span className="text-[13px] font-semibold text-[var(--text-primary)]">Workspace</span>
          <span className="inline-flex h-[26px] items-center rounded-[3px] border border-[var(--neutral-border)] bg-[var(--neutral-bg)] px-2 text-xs font-semibold text-[var(--neutral-text)]">
            {workspaceLabel}
          </span>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {isTenantOwner ? (
            <Button size="sm" onClick={() => navigate("/admin")}>
              Admin Console
            </Button>
          ) : null}
          <PlatformEntryLink />
        </div>
      </header>

      <div className="flex flex-1 flex-col min-h-0 lg:flex-row">
        <aside className="relative z-20 flex shrink-0 flex-col justify-between border-b border-[var(--border-default)] bg-[var(--bg-subtle)] px-3.5 py-4 lg:h-full lg:min-h-0 lg:w-60 lg:border-r lg:border-b-0">
          <div className="min-h-0 lg:flex-1 lg:overflow-y-auto">
            <Button
              size="sm"
              className="mb-2 min-h-10 lg:hidden"
              aria-expanded={navOpen}
              aria-controls="workspace-navigation"
              onClick={() => setNavOpen((prev) => !prev)}
            >
              <Menu className="h-4 w-4" aria-hidden="true" />
              Navigation
            </Button>

            <div className={cn(navOpen ? "block" : "hidden lg:block")}>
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

              <nav id="workspace-navigation" aria-label="Workspace navigation" className="space-y-3">
                {navGroups.map((group) => (
                  <div key={group.heading}>
                    <div className="px-2 pb-1 pt-1 text-[11px] font-semibold uppercase tracking-[0.04em] text-[var(--text-muted)]">
                      {group.heading}
                    </div>
                    <div className="flex flex-col gap-0.5">
                      {group.items.map(({ to, label, Icon, end }) => (
                        <NavLink
                          key={to}
                          to={to}
                          end={end}
                          onClick={() => setNavOpen(false)}
                          className={({ isActive }) =>
                            cn(
                              "flex min-h-[35px] items-center gap-2 rounded-[4px] border px-2.5 py-[7px] text-[13px] no-underline",
                              isActive
                                ? "border-[var(--border-default)] bg-[var(--bg-surface)] font-semibold text-[var(--text-primary)]"
                                : "border-transparent font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)]",
                            )
                          }
                        >
                          <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                          <span>{label}</span>
                        </NavLink>
                      ))}
                    </div>
                  </div>
                ))}
              </nav>
            </div>
          </div>

          <div className={cn("mt-3 shrink-0 border-t border-[var(--border-hairline)] pt-3 lg:mt-auto", navOpen ? "block" : "hidden lg:block")}>
            <SidebarAccountMenu onNavigate={() => setNavOpen(false)} />
          </div>
        </aside>

        <main className="min-w-0 flex-1 bg-[var(--bg-canvas)] px-5 py-6 sm:px-8 sm:py-7 lg:overflow-y-auto">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
