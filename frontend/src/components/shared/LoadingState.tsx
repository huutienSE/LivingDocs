import { Loader2 } from "lucide-react";

export interface LoadingStateProps {
  label?: string;
}

/**
 * Centered non-blocking loading indicator for shell and panel data fetches.
 */
export function LoadingState({ label = "Loading..." }: LoadingStateProps) {
  return (
    <div
      role="status"
      aria-live="polite"
      className="flex items-center justify-center gap-2 rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-8 text-[13px] text-[var(--text-secondary)]"
    >
      <Loader2 className="h-4 w-4 animate-spin text-[var(--accent-primary)]" aria-hidden="true" />
      <span>{label}</span>
    </div>
  );
}
