import * as React from "react";
import { cn } from "@/lib/utils";

export interface LabelProps extends React.LabelHTMLAttributes<HTMLLabelElement> {}

/**
 * Accessible form label paired with inputs via htmlFor.
 */
export const Label = React.forwardRef<HTMLLabelElement, LabelProps>(
  ({ className, ...props }, ref) => (
    <label
      ref={ref}
      className={cn("text-[13px] font-semibold text-[var(--text-primary)]", className)}
      {...props}
    />
  ),
);
Label.displayName = "Label";
