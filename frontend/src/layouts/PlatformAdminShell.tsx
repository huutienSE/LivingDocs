import { Link, Outlet } from "react-router-dom";
import { resolveTenantHomeRoute, useAuth } from "@/auth/AuthProvider";
import { BrandMark } from "@/components/shared/BrandMark";
import { SignOutButton } from "@/features/auth/SignOutButton";

export function PlatformAdminShell() {
  const { accessContext } = useAuth();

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
      <main className="mx-auto w-full max-w-[1320px] min-w-0 px-4 py-5 sm:px-8 sm:py-7">
        <Outlet />
      </main>
    </div>
  );
}
