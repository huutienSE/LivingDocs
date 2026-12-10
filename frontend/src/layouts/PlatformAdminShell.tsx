import { Link, Outlet } from "react-router-dom";
import { resolveTenantHomeRoute, useAuth } from "@/auth/AuthProvider";
import { BrandMark } from "@/components/shared/BrandMark";
import { SignOutButton } from "@/features/auth/SignOutButton";

export function PlatformAdminShell() {
  const { accessContext } = useAuth();

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)]">
      <header className="flex h-12 items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-5">
        <div className="flex items-center gap-3">
          <BrandMark />
          <span className="text-sm font-semibold">Platform Admin</span>
        </div>
        <div className="flex items-center gap-3">
          {accessContext && <Link to={resolveTenantHomeRoute(accessContext)}>
            {accessContext.tenantId ? "Organization" : "Onboarding"}
          </Link>}
          <SignOutButton />
        </div>
      </header>
      <main className="mx-auto w-full max-w-5xl p-6">
        <Outlet />
      </main>
    </div>
  );
}
