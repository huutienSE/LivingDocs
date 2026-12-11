import * as React from "react";
import { cn } from "@/lib/utils";

export interface InputProps extends React.InputHTMLAttributes<HTMLInputElement> {
  hasError?: boolean;
}

/**
 * Flat single-line text input with crisp 1px border and optional error outline.
 */
export const Input = React.forwardRef<HTMLInputElement, InputProps>(
  ({ className, hasError = false, ...props }, ref) => (
    <input
      ref={ref}
      className={cn(
        "h-[34px] w-full rounded-[4px] border bg-[var(--bg-surface)] px-2.5 text-[13px] text-[var(--text-primary)] placeholder:text-[var(--text-muted)] read-only:cursor-not-allowed read-only:bg-[var(--bg-subtle)] read-only:text-[var(--text-secondary)] disabled:cursor-not-allowed disabled:bg-[var(--bg-subtle)] disabled:text-[var(--text-muted)]",
        hasError ? "border-[var(--danger-border)]" : "border-[var(--border-default)]",
        className,
      )}
      {...props}
    />
  ),
);
Input.displayName = "Input";
