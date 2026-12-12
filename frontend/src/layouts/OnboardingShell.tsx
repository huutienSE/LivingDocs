import { Outlet } from "react-router-dom";
import { useAuth } from "@/auth/AuthProvider";
import { PlatformEntryLink } from "@/layouts/PlatformEntryLink";
import { ShellAccountLink } from "@/layouts/ShellAccountLink";
import { BrandMark } from "@/components/shared/BrandMark";
import { Lozenge } from "@/components/shared/Lozenge";
import { Separator } from "@/components/ui/separator";
import { SignOutButton } from "@/features/auth/SignOutButton";

/**
 * Minimal post-login shell for accounts not yet placed into an active tenant or workspace.
 */
export function OnboardingShell() {
  const { accessContext } = useAuth();

  const hasTenant = Boolean(accessContext?.tenantId);

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)]">
      <header className="flex h-12 shrink-0 items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-5">
        <div className="flex items-center gap-3">
          <BrandMark />
          <Separator orientation="vertical" />
          <span className="text-[13px] font-semibold text-[var(--text-primary)]">Onboarding</span>
        </div>
        <div className="flex items-center gap-2">
          <Lozenge>{hasTenant ? "No Workspace" : "No Organization"}</Lozenge>
          <PlatformEntryLink />
          <ShellAccountLink />
          <SignOutButton />
        </div>
      </header>

      <main className="flex-1 px-6 py-12">
        <div className="mx-auto max-w-[760px]">
          <Outlet />
        </div>
      </main>
    </div>
  );
}
