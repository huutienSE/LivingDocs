import * as React from "react";
import { cva, type VariantProps } from "class-variance-authority";
import { cn } from "@/lib/utils";

const lozengeVariants = cva(
  "inline-flex items-center whitespace-nowrap rounded-[3px] border px-1.5 py-[1px] text-[11px] font-semibold leading-4 tracking-[0.02em]",
  {
    variants: {
      tone: {
        neutral: "border-[var(--neutral-border)] bg-[var(--neutral-bg)] text-[var(--neutral-text)]",
        accent: "border-[var(--accent-border)] bg-[var(--accent-tint)] text-[var(--accent-hover)]",
        pending: "border-[var(--pending-border)] bg-[var(--pending-bg)] text-[var(--pending-text)]",
        success: "border-[var(--success-border)] bg-[var(--success-bg)] text-[var(--success-text)]",
        danger: "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-text)]",
      },
    },
    defaultVariants: {
      tone: "neutral",
    },
  },
);

export interface LozengeProps
  extends React.HTMLAttributes<HTMLSpanElement>,
    VariantProps<typeof lozengeVariants> {
  mono?: boolean;
}

/**
 * Jira-style compact status badge with 3px radius and 1px border.
 */
export function Lozenge({ className, tone, mono = false, ...props }: LozengeProps) {
  return (
    <span
      className={cn(
        lozengeVariants({ tone }),
        mono ? "font-mono-meta text-[11px] normal-case" : "uppercase",
        className,
      )}
      {...props}
    />
  );
}
