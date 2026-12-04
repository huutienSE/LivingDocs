import { EmptyState } from "@/components/shared/EmptyState";

export interface AdminSectionPlaceholderProps {
  title: string;
  description: string;
}

/**
 * Clean placeholder rendered for upcoming Organization Admin sections before Phase 2 lands.
 */
export function AdminSectionPlaceholder({ title, description }: AdminSectionPlaceholderProps) {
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
        description="This management view will become active in the next milestone."
      />
    </div>
  );
}
