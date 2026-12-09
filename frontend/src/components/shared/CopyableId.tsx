import * as React from "react";
import { Check, Copy } from "lucide-react";
import { shortId } from "@/lib/format";
import { cn } from "@/lib/utils";

export interface CopyableIdProps {
  value: string;
  full?: boolean;
  className?: string;
}

/**
 * Compact monospace identifier display with one-click clipboard copy.
 */
export function CopyableId({ value, full = false, className }: CopyableIdProps) {
  const [copied, setCopied] = React.useState(false);

  const handleCopy = async (event: React.MouseEvent) => {
    event.stopPropagation();
    try {
      await navigator.clipboard?.writeText(value);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      // Clipboard API may be unavailable in restricted contexts; ignore silently.
    }
  };

  return (
    <span className={cn("inline-flex items-center gap-1.5", className)}>
      <span className="font-mono-meta text-[var(--text-primary)]" title={value}>
        {full ? value : shortId(value)}
      </span>
      <button
        type="button"
        onClick={(e) => void handleCopy(e)}
        aria-label={copied ? `Copied ${value}` : `Copy ${value}`}
        title={copied ? "Copied" : `Copy ${value}`}
        className="inline-flex h-5 w-5 items-center justify-center rounded-[3px] border border-transparent text-[var(--text-muted)] hover:border-[var(--border-default)] hover:bg-[var(--bg-subtle)] hover:text-[var(--text-primary)]"
      >
        {copied ? (
          <Check className="h-3 w-3 text-[var(--success-text)]" aria-hidden="true" />
        ) : (
          <Copy className="h-3 w-3" aria-hidden="true" />
        )}
      </button>
    </span>
  );
}
