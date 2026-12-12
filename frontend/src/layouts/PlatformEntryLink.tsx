import { ShieldCheck } from "lucide-react";
import { Link } from "react-router-dom";
import { useAuth } from "@/auth/AuthProvider";
import { resolvePlatformHome } from "@/auth/platformAccess";

export function PlatformEntryLink() {
  const { accessContext } = useAuth();
  const href = resolvePlatformHome(accessContext);
  if (!href) {
    return null;
  }
  return (
    <Link
      to={href}
      className="inline-flex h-7 items-center gap-1.5 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-2.5 text-xs font-medium text-[var(--text-primary)] no-underline hover:bg-[var(--bg-hover)]"
    >
      <ShieldCheck className="h-3.5 w-3.5 text-[var(--accent-primary)]" aria-hidden="true" />
      <span>Platform Admin</span>
    </Link>
  );
}
