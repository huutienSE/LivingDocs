import { Building2, ClipboardList, History, LayoutGrid, Menu, ShieldCheck, Users } from "lucide-react";
import { useState } from "react";
import { Link, NavLink, Outlet } from "react-router-dom";
import { resolveTenantHomeRoute, useAuth } from "@/auth/AuthProvider";
import { canOpenPlatformPage, platformHref, type PlatformPage } from "@/auth/platformAccess";
import { BrandMark } from "@/components/shared/BrandMark";
import { Button } from "@/components/ui/button";
import { SignOutButton } from "@/features/auth/SignOutButton";

const navigation = [
  { label: "Administration", items: [
    { page: "overview", label: "Overview", icon: LayoutGrid },
    { page: "queue", label: "Provisioning Requests", icon: ClipboardList },
    { page: "organizations", label: "Organizations", icon: Building2 },
    { page: "accounts", label: "Accounts", icon: Users },
    { page: "administrators", label: "Platform Administrators", icon: ShieldCheck },
  ] },
  { label: "Operations", items: [{ page: "audit", label: "Audit Logs", icon: History }] },
] satisfies { label: string; items: { page: PlatformPage; label: string; icon: typeof LayoutGrid }[] }[];

export function PlatformAdminShell() {
  const { accessContext } = useAuth();
  const [navigationOpen, setNavigationOpen] = useState(false);

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)]">
      <header className="flex min-h-[52px] flex-wrap items-center justify-between gap-3 border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-4 py-2.5 sm:px-7">
        <div className="flex flex-wrap items-center gap-3">
          <BrandMark />
          <span className="border-l border-[var(--border-default)] pl-3 text-[13px] font-medium text-[var(--text-secondary)]">Platform Admin</span>
        </div>
        <div className="ml-auto flex items-center gap-4 text-[13px]">
          {accessContext && <Link className="text-[var(--accent-primary)] hover:underline" to={resolveTenantHomeRoute(accessContext)}>
            {accessContext.tenantId ? "Organization" : "Onboarding"}
          </Link>}
          <SignOutButton />
        </div>
      </header>
      <div className="flex flex-1 flex-col lg:grid lg:grid-cols-[240px_minmax(0,1fr)]">
        <aside className="border-b border-[var(--border-default)] bg-[var(--bg-subtle)] lg:border-r lg:border-b-0">
          <Button className="m-3 min-h-11 lg:hidden" aria-expanded={navigationOpen} aria-controls="platform-navigation"
            onClick={() => setNavigationOpen(!navigationOpen)}>
            <Menu aria-hidden="true" /> Navigation
          </Button>
          <nav id="platform-navigation" aria-label="Platform navigation" className={navigationOpen ? "block" : "hidden lg:block"}>
            {navigation.map(({ label, items }) => {
              const visible = items.filter(({ page }) => canOpenPlatformPage(accessContext, page));
              if (!visible.length) return null;
              return <section key={label} className="border-b border-[var(--border-hairline)] px-3 py-3">
                <h2 className="mb-1 px-2 text-[11px] font-semibold tracking-wide text-[var(--text-secondary)] uppercase">{label}</h2>
                <ul className="space-y-0.5">
                  {visible.map(({ page, label: title, icon: Icon }) => <li key={page}>
                    <NavLink to={platformHref(page)} onClick={() => setNavigationOpen(false)}
                      className="flex min-h-11 items-center gap-2.5 rounded-[4px] border border-transparent px-2 text-[13px] hover:bg-[var(--bg-hover)] aria-[current=page]:border-[var(--accent-border)] aria-[current=page]:bg-[var(--bg-selected)] aria-[current=page]:font-semibold aria-[current=page]:text-[var(--accent-hover)]">
                      <Icon className="size-4 shrink-0 text-[var(--accent-hover)]" aria-hidden="true" />{title}
                    </NavLink>
                  </li>)}
                </ul>
              </section>;
            })}
          </nav>
        </aside>
        <main className="mx-auto w-full max-w-[1320px] min-w-0 px-4 py-5 sm:px-8 sm:py-7">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
