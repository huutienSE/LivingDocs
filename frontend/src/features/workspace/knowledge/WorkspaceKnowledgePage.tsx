import { Link, useParams } from "react-router-dom";
import { EmptyState } from "@/components/shared/EmptyState";

export function WorkspaceKnowledgePage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  return (
    <div className="space-y-3">
      <EmptyState
        title="Knowledge Search is planned"
        description="Browse workspace documents in the Core Release."
      />
      <Link className="text-sm font-medium text-[var(--accent-primary)]" to={`/workspaces/${workspaceId}/documents`}>
        Go to Documents
      </Link>
    </div>
  );
}
