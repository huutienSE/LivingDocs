import * as React from "react";
import { Building2, ChevronRight, KeyRound, Lock, Mail, Menu, User } from "lucide-react";
import { NavLink, Outlet, useNavigate } from "react-router-dom";
import { useAuth } from "@/auth/AuthProvider";
import { BrandMark } from "@/components/shared/BrandMark";
import { Lozenge } from "@/components/shared/Lozenge";
import { Button } from "@/components/ui/button";
import { Separator } from "@/components/ui/separator";
import { PlatformEntryLink } from "@/layouts/PlatformEntryLink";
import { SidebarAccountMenu } from "@/layouts/SidebarAccountMenu";
import { cn } from "@/lib/utils";

const ACCOUNT_NAV_ITEMS = [
  { to: "/account", label: "Profile & Overview", Icon: User, end: true },
  { to: "/account/access", label: "Access & Permissions", Icon: KeyRound, end: false },
  { to: "/account/security", label: "Security & Sign-in", Icon: Lock, end: false },
  { to: "/account/requests", label: "Invitations & Requests", Icon: Mail, end: false },
];

/**
 * Identity Hub shell uniting profile, scoped access inspection, security linking, and invitations.
 */
export function AccountShell() {
  const navigate = useNavigate();
  const { accessContext } = useAuth();
  const [navOpen, setNavOpen] = React.useState(false);

  const isTenantOwner = Boolean(accessContext?.tenantRoles.includes("TENANT_OWNER"));
  const firstWorkspaceId = accessContext?.workspaceGrants[0]?.workspaceId;

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)] lg:h-screen lg:overflow-hidden">
      <header className="flex min-h-[52px] shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-6 py-2.5">
        <div className="flex items-center gap-3">
          <BrandMark />
          <Separator orientation="vertical" />
          <span className="text-[13px] font-semibold text-[var(--text-primary)]">Identity Hub</span>
          {accessContext?.tenantId ? (
            <Lozenge tone="neutral">{accessContext.tenantName?.trim() || "Organization"}</Lozenge>
          ) : accessContext ? (
            <Lozenge tone="neutral">No Organization</Lozenge>
          ) : null}
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {isTenantOwner ? (
            <Button size="sm" onClick={() => navigate("/admin")}>
              <Building2 className="h-3.5 w-3.5" aria-hidden="true" />
              Admin Console
            </Button>
          ) : null}
          {firstWorkspaceId ? (
            <Button size="sm" onClick={() => navigate(`/workspaces/${firstWorkspaceId}`)}>
              Open Workspace
              <ChevronRight className="h-3.5 w-3.5" aria-hidden="true" />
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
              aria-controls="account-navigation"
              onClick={() => setNavOpen((prev) => !prev)}
            >
              <Menu className="h-4 w-4" aria-hidden="true" />
              Navigation
            </Button>

            <div className={cn(navOpen ? "block" : "hidden lg:block")}>
              <div className="px-2 pb-1 pt-1.5 text-[11px] font-semibold uppercase tracking-[0.04em] text-[var(--text-muted)]">
                Account
              </div>
              <nav id="account-navigation" aria-label="Account navigation" className="flex flex-col gap-0.5">
                {ACCOUNT_NAV_ITEMS.map(({ to, label, Icon, end }) => (
                  <NavLink
                    key={to}
                    to={to}
                    end={end}
                    onClick={() => setNavOpen(false)}
                    className={({ isActive }) =>
                      cn(
                        "flex min-h-[36px] items-center gap-2 rounded-[4px] border px-2.5 py-[7px] text-[13px] no-underline",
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
              </nav>
            </div>
          </div>

          <div className={cn("mt-3 shrink-0 border-t border-[var(--border-hairline)] pt-3 lg:mt-auto", navOpen ? "block" : "hidden lg:block")}>
            <SidebarAccountMenu onNavigate={() => setNavOpen(false)} />
          </div>
        </aside>

        <main className="min-w-0 flex-1 bg-[var(--bg-canvas)] lg:overflow-y-auto">
          <div className="mx-auto w-full max-w-[1220px] px-5 py-6 sm:px-8 sm:py-7">
            <Outlet />
          </div>
        </main>
      </div>
    </div>
  );
}
