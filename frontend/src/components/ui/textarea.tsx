import * as React from "react";
import { cn } from "@/lib/utils";

export interface TextareaProps extends React.TextareaHTMLAttributes<HTMLTextAreaElement> {
  hasError?: boolean;
}

/**
 * Flat multi-line textarea matching Input border and disabled states.
 */
export const Textarea = React.forwardRef<HTMLTextAreaElement, TextareaProps>(
  ({ className, hasError = false, ...props }, ref) => (
    <textarea
      ref={ref}
      className={cn(
        "min-h-[88px] w-full rounded-[4px] border bg-[var(--bg-surface)] px-2.5 py-2 text-[13px] text-[var(--text-primary)] placeholder:text-[var(--text-muted)] read-only:cursor-not-allowed read-only:bg-[var(--bg-subtle)] read-only:text-[var(--text-secondary)] disabled:cursor-not-allowed disabled:bg-[var(--bg-subtle)] disabled:text-[var(--text-muted)]",
        hasError ? "border-[var(--danger-border)]" : "border-[var(--border-default)]",
        className,
      )}
      {...props}
    />
  ),
);
Textarea.displayName = "Textarea";
