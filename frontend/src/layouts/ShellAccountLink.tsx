import { Link, useLocation } from "react-router-dom";
import { useAuth } from "@/auth/AuthProvider";
import { cn } from "@/lib/utils";

function resolveInitials(email?: string, identityId?: string): string {
  const source = (email ?? identityId ?? "U").trim();
  const local = source.split("@")[0] ?? source;
  const parts = local.split(/[._-]+/).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0][0]}${parts[1][0]}`.toUpperCase();
  }
  return local.slice(0, 2).toUpperCase() || "U";
}

/**
 * Compact header link routing to the unified Identity Hub (/account) without duplicating email text.
 */
export function ShellAccountLink() {
  const { accessContext } = useAuth();
  const { pathname } = useLocation();
  const isCurrent = pathname.startsWith("/account");
  const initials = resolveInitials(accessContext?.email, accessContext?.identityId);

  return (
    <Link
      to="/account"
      aria-label="Account settings"
      title={accessContext?.email ?? accessContext?.identityId ?? "Account"}
      aria-current={isCurrent ? "page" : undefined}
      className={cn(
        "inline-flex h-[30px] items-center gap-1.5 rounded-[4px] border px-2.5 pl-1 text-xs font-medium no-underline transition-colors",
        isCurrent
          ? "border-[var(--accent-border)] bg-[var(--bg-selected)] font-semibold text-[var(--accent-hover)]"
          : "border-[var(--border-default)] bg-[var(--bg-canvas)] text-[var(--text-primary)] hover:bg-[var(--bg-hover)]",
      )}
    >
      <span
        aria-hidden="true"
        className="grid h-[22px] w-[22px] place-items-center rounded-[3px] bg-[var(--accent-primary)] text-[11px] font-bold text-white"
      >
        {initials}
      </span>
      <span className="hidden sm:inline">Account</span>
    </Link>
  );
}
