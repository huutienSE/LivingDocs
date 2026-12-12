import * as React from "react";
import { AlertCircle, CheckCircle2, Info, XCircle } from "lucide-react";
import { cva, type VariantProps } from "class-variance-authority";
import { cn } from "@/lib/utils";

const alertVariants = cva(
  "flex items-start gap-2.5 rounded-[6px] border px-4 py-3 text-[13px]",
  {
    variants: {
      variant: {
        info: "border-[var(--accent-border)] bg-[var(--accent-tint)] text-[var(--text-primary)]",
        warning: "border-[var(--pending-border)] bg-[var(--pending-bg)] text-[var(--pending-text)]",
        danger: "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-text)]",
        success: "border-[var(--success-border)] bg-[var(--success-bg)] text-[var(--success-text)]",
      },
    },
    defaultVariants: {
      variant: "info",
    },
  },
);

const alertIconMap = {
  info: Info,
  warning: AlertCircle,
  danger: XCircle,
  success: CheckCircle2,
} as const;

export interface AlertProps
  extends React.HTMLAttributes<HTMLDivElement>,
    VariantProps<typeof alertVariants> {}

/**
 * Semantic inline banner for status notices, session warnings, and validation errors.
 */
export const Alert = React.forwardRef<HTMLDivElement, AlertProps>(
  ({ className, variant = "info", children, ...props }, ref) => {
    const resolvedVariant = variant ?? "info";
    const Icon = alertIconMap[resolvedVariant];
    return (
      <div
        ref={ref}
        role={resolvedVariant === "danger" || resolvedVariant === "warning" ? "alert" : "status"}
        className={cn(alertVariants({ variant: resolvedVariant }), className)}
        {...props}
      >
        <Icon
          className={
            resolvedVariant === "info"
              ? "mt-0.5 h-4 w-4 shrink-0 text-[var(--accent-primary)]"
              : "mt-0.5 h-4 w-4 shrink-0"
          }
          aria-hidden="true"
        />
        <div className="min-w-0 flex-1">{children}</div>
      </div>
    );
  },
);
Alert.displayName = "Alert";
