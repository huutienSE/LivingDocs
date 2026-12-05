import { FileText } from "lucide-react";
import { cn } from "@/lib/utils";

export interface BrandMarkProps {
  className?: string;
}

/**
 * LivingDocs header brand mark using a flat accent badge and Lucide document glyph.
 */
export function BrandMark({ className }: BrandMarkProps) {
  return (
    <span className={cn("inline-flex items-center gap-2 text-[15px] font-semibold text-[var(--text-primary)]", className)}>
      <span
        aria-hidden="true"
        className="inline-flex h-[22px] w-[22px] items-center justify-center rounded-[4px] bg-[var(--accent-primary)] text-white"
      >
        <FileText className="h-3.5 w-3.5" strokeWidth={2.2} />
      </span>
      <span>LivingDocs</span>
    </span>
  );
}
