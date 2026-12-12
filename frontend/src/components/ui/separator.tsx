import * as React from "react";
import { cn } from "@/lib/utils";

export interface SeparatorProps extends React.HTMLAttributes<HTMLDivElement> {
  orientation?: "horizontal" | "vertical";
}

/**
 * Crisp 1px hairline divider.
 */
export function Separator({ className, orientation = "horizontal", ...props }: SeparatorProps) {
  return (
    <div
      role="separator"
      aria-orientation={orientation}
      className={cn(
        orientation === "vertical"
          ? "h-[18px] w-px bg-[var(--border-default)]"
          : "h-px w-full bg-[var(--border-hairline)]",
        className,
      )}
      {...props}
    />
  );
}
