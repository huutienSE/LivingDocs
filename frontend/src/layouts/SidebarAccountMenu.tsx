import * as React from "react";
import { ChevronsUpDown, KeyRound, Lock, LogOut, Mail, User } from "lucide-react";
import { Link, useLocation } from "react-router-dom";
import { describeError } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { cn } from "@/lib/utils";

const ACCOUNT_MENU_ITEMS = [
  { to: "/account", label: "Profile & Overview", Icon: User, end: true },
  { to: "/account/access", label: "Access & Permissions", Icon: KeyRound, end: false },
  { to: "/account/security", label: "Security & Sign-in", Icon: Lock, end: false },
  { to: "/account/requests", label: "Invitations & Requests", Icon: Mail, end: false },
];

function resolveInitials(email?: string, identityId?: string): string {
  const source = (email ?? identityId ?? "U").trim();
  const local = source.split("@")[0] ?? source;
  const parts = local.split(/[._-]+/).filter(Boolean);
  if (parts.length >= 2) {
    return `${parts[0][0]}${parts[1][0]}`.toUpperCase();
  }
  return local.slice(0, 2).toUpperCase() || "U";
}

function resolveDisplayName(email?: string): string {
  if (!email) {
    return "Account";
  }
  const local = email.split("@")[0] ?? "";
  const words = local
    .split(/[._-]+/)
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1).toLowerCase());
  return words.length > 0 ? words.join(" ") : "Account";
}

function resolveSubtext(email?: string, identityId?: string): string {
  if (email) {
    return email;
  }
  if (identityId) {
    return `ID ${identityId.slice(0, 8)}`;
  }
  return "Signed in";
}

/**
 * Sidebar footer account trigger and floating menu linking to Identity Hub and Sign out.
 */
export function SidebarAccountMenu({ onNavigate }: { onNavigate?: () => void }) {
  const { accessContext, signOut, isSigningOut } = useAuth();
  const { pathname } = useLocation();
  const [open, setOpen] = React.useState(false);
  const [signOutError, setSignOutError] = React.useState<string | null>(null);
  const containerRef = React.useRef<HTMLDivElement>(null);

  const initials = resolveInitials(accessContext?.email, accessContext?.identityId);
  const displayName = resolveDisplayName(accessContext?.email);
  const subtext = resolveSubtext(accessContext?.email, accessContext?.identityId);

  React.useEffect(() => {
    if (!open) {
      return;
    }
    const handleMouseDown = (event: MouseEvent) => {
      if (containerRef.current && !containerRef.current.contains(event.target as Node)) {
        setOpen(false);
      }
    };
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setOpen(false);
      }
    };
    document.addEventListener("mousedown", handleMouseDown);
    document.addEventListener("keydown", handleKeyDown);
    return () => {
      document.removeEventListener("mousedown", handleMouseDown);
      document.removeEventListener("keydown", handleKeyDown);
    };
  }, [open]);

  async function handleSignOut() {
    setSignOutError(null);
    try {
      await signOut();
    } catch (problem) {
      setSignOutError(describeError(problem));
    }
  }

  return (
    <div ref={containerRef} className="relative">
      <button
        type="button"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label="Account menu"
        title={accessContext?.email ?? accessContext?.identityId ?? "Account"}
        onClick={() => {
          setSignOutError(null);
          setOpen((prev) => !prev);
        }}
        className={cn(
          "flex w-full items-center gap-2.5 rounded-[4px] border px-2 py-2 text-left transition-colors hover:border-[var(--border-default)] hover:bg-[var(--bg-surface)]",
          open
            ? "border-[var(--border-default)] bg-[var(--bg-surface)]"
            : "border-transparent",
        )}
      >
        <span
          aria-hidden="true"
          className="grid h-7 w-7 shrink-0 place-items-center rounded-[3px] bg-[var(--accent-primary)] text-[11px] font-bold text-white"
        >
          {initials}
        </span>
        <span className="min-w-0 flex-1">
          <span className="block truncate text-[13px] font-semibold leading-tight text-[var(--text-primary)]">
            {displayName}
          </span>
          <span className="block truncate text-[11px] leading-tight text-[var(--text-secondary)]">
            {subtext}
          </span>
        </span>
        <ChevronsUpDown className="h-3.5 w-3.5 shrink-0 text-[var(--text-muted)]" aria-hidden="true" />
      </button>

      {open ? (
        <div
          role="menu"
          aria-label="Account actions"
          className="absolute bottom-full left-0 z-50 mb-2 w-60 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-1 shadow-md lg:bottom-0 lg:left-full lg:mb-0 lg:ml-2"
        >
          <div className="flex items-center gap-2.5 px-2.5 py-2">
            <span
              aria-hidden="true"
              className="grid h-7 w-7 shrink-0 place-items-center rounded-[3px] bg-[var(--accent-primary)] text-[11px] font-bold text-white"
            >
              {initials}
            </span>
            <div className="min-w-0 flex-1">
              <div className="truncate text-[13px] font-semibold leading-tight text-[var(--text-primary)]">
                {displayName}
              </div>
              <div className="truncate text-[11px] leading-tight text-[var(--text-secondary)]">
                {subtext}
              </div>
            </div>
          </div>

          <div className="my-1 border-t border-[var(--border-hairline)]" />

          <div className="flex flex-col gap-0.5">
            {ACCOUNT_MENU_ITEMS.map(({ to, label, Icon, end }) => {
              const isActive = end ? pathname === to : pathname.startsWith(to);
              return (
                <Link
                  key={to}
                  to={to}
                  role="menuitem"
                  onClick={() => {
                    setOpen(false);
                    onNavigate?.();
                  }}
                  className={cn(
                    "flex min-h-[32px] items-center gap-2 rounded-[4px] px-2.5 py-1.5 text-[13px] no-underline transition-colors",
                    isActive
                      ? "bg-[var(--bg-selected)] font-semibold text-[var(--accent-hover)]"
                      : "font-medium text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)]",
                  )}
                >
                  <Icon className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                  <span>{label}</span>
                </Link>
              );
            })}
          </div>

          <div className="my-1 border-t border-[var(--border-hairline)]" />

          {signOutError ? (
            <div
              role="alert"
              className="mx-1.5 mb-1 rounded-[3px] border border-[var(--danger-border)] bg-[var(--danger-bg)] px-2 py-1 text-xs text-[var(--danger-text)]"
            >
              {signOutError}
            </div>
          ) : null}

          <button
            type="button"
            role="menuitem"
            disabled={isSigningOut}
            onClick={() => void handleSignOut()}
            className="flex min-h-[32px] w-full items-center gap-2 rounded-[4px] px-2.5 py-1.5 text-left text-[13px] font-medium text-[var(--danger-text)] hover:bg-[var(--danger-bg)] disabled:opacity-50"
          >
            <LogOut className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{isSigningOut ? "Signing out..." : "Sign out"}</span>
          </button>
        </div>
      ) : null}
    </div>
  );
}
