import { EmptyState } from "@/components/shared/EmptyState";

export interface WorkspaceSectionPlaceholderProps {
  title: string;
  description: string;
}

/**
 * Clean placeholder rendered for upcoming workspace modules (Documents, Review, Approvals, Repositories).
 */
export function WorkspaceSectionPlaceholder({
  title,
  description,
}: WorkspaceSectionPlaceholderProps) {
  return (
    <div>
      <div className="mb-4 border-b border-[var(--border-hairline)] pb-3.5">
        <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
          {title}
        </h1>
        <p className="mt-1 text-[13px] text-[var(--text-secondary)]">{description}</p>
      </div>
      <EmptyState
        title={`${title} is not enabled yet`}
        description="This workspace module will become available once enabled for your workspace."
      />
    </div>
  );
}
