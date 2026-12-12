import { useQuery } from "@tanstack/react-query";
import {
  Activity,
  Bell,
  Building2,
  ClipboardList,
  Cpu,
  Database,
  History,
  KeyRound,
  LayoutGrid,
  Menu,
  Play,
  ShieldCheck,
  Users,
} from "lucide-react";
import { useState } from "react";
import { Link, NavLink, Outlet } from "react-router-dom";
import { readPlatformOverview } from "@/api/platformAdministrationApi";
import { resolveTenantHomeRoute, useAuth } from "@/auth/AuthProvider";
import { canOpenPlatformPage, platformHref, type PlatformPage } from "@/auth/platformAccess";
import { BrandMark } from "@/components/shared/BrandMark";
import { Lozenge } from "@/components/shared/Lozenge";
import { Button } from "@/components/ui/button";
import { Separator } from "@/components/ui/separator";
import { SidebarAccountMenu } from "@/layouts/SidebarAccountMenu";
import { cn } from "@/lib/utils";

const adminNav = [
  { page: "overview", label: "Overview", icon: LayoutGrid },
  { page: "queue", label: "Provisioning Requests", icon: ClipboardList },
  { page: "organizations", label: "Organizations", icon: Building2 },
  { page: "accounts", label: "Accounts", icon: Users },
  { page: "administrators", label: "Platform Administrators", icon: ShieldCheck },
] satisfies { page: PlatformPage; label: string; icon: typeof LayoutGrid }[];

const configurationNav = [
  { to: "/platform/configuration/auth", label: "Auth & Integrations", icon: KeyRound },
  { to: "/platform/configuration/triggers", label: "Trigger & Analysis", icon: Play },
  { to: "/platform/configuration/ai", label: "AI & Retrieval", icon: Cpu },
  { to: "/platform/configuration/retention", label: "Retention & Alerts", icon: Bell },
] as const;

export function PlatformAdminShell() {
  const { accessContext } = useAuth();
  const [navigationOpen, setNavigationOpen] = useState(false);

  const overviewQuery = useQuery({
    queryKey: ["platform-administration", accessContext?.identityId, accessContext?.platformAuthority?.authzRevision, "overview"],
    queryFn: ({ signal }) => readPlatformOverview(signal),
    enabled: false,
  });
  const pendingQueueCount = overviewQuery.data?.pendingProvisioningRequests ?? 0;
  const visibleAdminItems = adminNav.filter(({ page }) => canOpenPlatformPage(accessContext, page));
  const canViewAudit = canOpenPlatformPage(accessContext, "audit");

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)] lg:h-screen lg:overflow-hidden">
      <header className="flex min-h-[52px] shrink-0 flex-wrap items-center justify-between gap-3 border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-5 py-2.5 sm:px-7">
        <div className="flex flex-wrap items-center gap-3">
          <BrandMark />
          <Separator orientation="vertical" />
          <Lozenge tone="accent">Platform Admin</Lozenge>
        </div>
        <div className="ml-auto flex flex-wrap items-center gap-2 text-[13px]">
          {accessContext ? (
            <Link
              className="inline-flex h-7 items-center gap-1.5 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-2.5 text-xs font-medium text-[var(--text-primary)] no-underline hover:bg-[var(--bg-hover)]"
              to={resolveTenantHomeRoute(accessContext)}
            >
              <Building2 className="h-3.5 w-3.5 text-[var(--text-secondary)]" aria-hidden="true" />
              <span>{accessContext.tenantId ? "Organization" : "Account & Requests"}</span>
            </Link>
          ) : null}
        </div>
      </header>

      <div className="flex min-h-0 flex-1 flex-col lg:grid lg:grid-cols-[248px_minmax(0,1fr)]">
        <aside className="relative z-20 flex flex-col justify-between border-b border-[var(--border-default)] bg-[var(--bg-subtle)] lg:h-full lg:min-h-0 lg:border-r lg:border-b-0">
          <Button
            size="sm"
            className="m-3 min-h-10 lg:hidden"
            aria-expanded={navigationOpen}
            aria-controls="platform-navigation"
            onClick={() => setNavigationOpen(!navigationOpen)}
          >
            <Menu aria-hidden="true" /> Navigation
          </Button>
          <nav
            id="platform-navigation"
            aria-label="Platform navigation"
            className={cn("min-h-0 lg:flex-1 lg:overflow-y-auto", navigationOpen ? "block" : "hidden lg:block")}
          >
            {visibleAdminItems.length > 0 ? (
              <section className="border-b border-[var(--border-hairline)] px-3.5 py-3.5">
                <h2 className="mb-1 px-2 text-[11px] font-semibold tracking-wide text-[var(--text-secondary)] uppercase">
                  Administration
                </h2>
                <ul className="space-y-0.5">
                  {visibleAdminItems.map(({ page, label, icon: Icon }) => (
                    <li key={page}>
                      <NavLink
                        to={platformHref(page)}
                        onClick={() => setNavigationOpen(false)}
                        className="flex min-h-[38px] items-center justify-between gap-2 rounded-[4px] border border-transparent px-2 text-[13px] font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)] aria-[current=page]:border-[var(--accent-border)] aria-[current=page]:bg-[var(--bg-selected)] aria-[current=page]:font-semibold aria-[current=page]:text-[var(--accent-hover)]"
                      >
                        <span className="flex items-center gap-2.5">
                          <Icon className="size-4 shrink-0" aria-hidden="true" />
                          <span>{label}</span>
                        </span>
                        {page === "queue" && pendingQueueCount > 0 ? (
                          <span
                            aria-hidden="true"
                            className="font-mono-meta rounded-[3px] border border-[var(--pending-border)] bg-[var(--pending-bg)] px-1.5 text-[11px] font-semibold text-[var(--pending-text)]"
                          >
                            {pendingQueueCount}
                          </span>
                        ) : null}
                      </NavLink>
                    </li>
                  ))}
                </ul>
              </section>
            ) : null}

            <section className="border-b border-[var(--border-hairline)] px-3.5 py-3.5">
              <div className="mb-1 flex items-center justify-between px-2">
                <h2 className="text-[11px] font-semibold tracking-wide text-[var(--text-secondary)] uppercase">
                  Configuration
                </h2>
                <span className="rounded-[3px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-1.5 py-0.5 text-[10px] font-medium text-[var(--text-muted)]">
                  Planned
                </span>
              </div>
              <ul className="space-y-0.5">
                {configurationNav.map(({ to, label, icon: Icon }) => (
                  <li key={to}>
                    <NavLink
                      to={to}
                      onClick={() => setNavigationOpen(false)}
                      className="flex min-h-[36px] items-center gap-2.5 rounded-[4px] border border-transparent px-2 text-[13px] font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)] aria-[current=page]:border-[var(--accent-border)] aria-[current=page]:bg-[var(--bg-selected)] aria-[current=page]:font-semibold aria-[current=page]:text-[var(--accent-hover)]"
                    >
                      <Icon className="size-4 shrink-0" aria-hidden="true" />
                      <span>{label}</span>
                    </NavLink>
                  </li>
                ))}
              </ul>
            </section>

            <section className="px-3.5 py-3.5">
              <h2 className="mb-1 px-2 text-[11px] font-semibold tracking-wide text-[var(--text-secondary)] uppercase">
                Operations
              </h2>
              <ul className="space-y-0.5">
                <li>
                  <NavLink
                    to="/platform/operations/jobs"
                    onClick={() => setNavigationOpen(false)}
                    className="flex min-h-[36px] items-center gap-2.5 rounded-[4px] border border-transparent px-2 text-[13px] font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)] aria-[current=page]:border-[var(--accent-border)] aria-[current=page]:bg-[var(--bg-selected)] aria-[current=page]:font-semibold aria-[current=page]:text-[var(--accent-hover)]"
                  >
                    <Database className="size-4 shrink-0" aria-hidden="true" />
                    <span>Processing Jobs</span>
                  </NavLink>
                </li>
                <li>
                  <NavLink
                    to="/platform/operations/health"
                    onClick={() => setNavigationOpen(false)}
                    className="flex min-h-[36px] items-center gap-2.5 rounded-[4px] border border-transparent px-2 text-[13px] font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)] aria-[current=page]:border-[var(--accent-border)] aria-[current=page]:bg-[var(--bg-selected)] aria-[current=page]:font-semibold aria-[current=page]:text-[var(--accent-hover)]"
                  >
                    <Activity className="size-4 shrink-0" aria-hidden="true" />
                    <span>System Health</span>
                  </NavLink>
                </li>
                {canViewAudit ? (
                  <li>
                    <NavLink
                      to={platformHref("audit")}
                      onClick={() => setNavigationOpen(false)}
                      className="flex min-h-[38px] items-center gap-2.5 rounded-[4px] border border-transparent px-2 text-[13px] font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)] aria-[current=page]:border-[var(--accent-border)] aria-[current=page]:bg-[var(--bg-selected)] aria-[current=page]:font-semibold aria-[current=page]:text-[var(--accent-hover)]"
                    >
                      <History className="size-4 shrink-0" aria-hidden="true" />
                      <span>Audit Logs</span>
                    </NavLink>
                  </li>
                ) : null}
              </ul>
            </section>
          </nav>
          <div className={cn("shrink-0 border-t border-[var(--border-hairline)] px-3 py-3 lg:mt-auto", navigationOpen ? "block" : "hidden lg:block")}>
            <SidebarAccountMenu onNavigate={() => setNavigationOpen(false)} />
          </div>
        </aside>
        <main className="min-w-0 bg-[var(--bg-canvas)] lg:h-full lg:overflow-y-auto">
          <div className="mx-auto w-full max-w-[1320px] px-5 py-6 sm:px-8 sm:py-7">
            <Outlet />
          </div>
        </main>
      </div>
    </div>
  );
}
