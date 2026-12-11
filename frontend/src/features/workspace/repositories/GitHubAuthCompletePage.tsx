import * as React from "react";
import { Link, Navigate, useNavigate, useSearchParams } from "react-router-dom";
import { resolvePendingGitHubWorkspace } from "@/api/client/sessionConnections";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { ErrorState } from "@/components/shared/ErrorState";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { formatWorkspaceLabel } from "@/layouts/WorkspaceShell";
import { UUID_REGEX } from "@/lib/format";

/**
 * Handles the GitHub OAuth completion redirect and returns to the originating workspace repositories page.
 */
export function GitHubAuthCompletePage() {
  const { accessContext } = useAuth();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();

  const contextId = (searchParams.get("contextId") ?? "").trim();
  const isValidContext = UUID_REGEX.test(contextId);

  const savedWorkspaceId = isValidContext ? resolvePendingGitHubWorkspace(contextId) : null;
  const grants = accessContext?.workspaceGrants ?? [];
  const connectGrants = grants.filter((grant) =>
    grant.permissions.includes("REPOSITORY_CONNECT"),
  );
  const candidateGrants = connectGrants.length > 0 ? connectGrants : grants;

  const [selectedWorkspaceId, setSelectedWorkspaceId] = React.useState(
    () => candidateGrants[0]?.workspaceId ?? "",
  );

  React.useEffect(() => {
    if (!selectedWorkspaceId && candidateGrants.length > 0) {
      setSelectedWorkspaceId(candidateGrants[0].workspaceId);
    }
  }, [candidateGrants, selectedWorkspaceId]);

  if (!accessContext) {
    return null;
  }

  if (!isValidContext) {
    return (
      <div className="mx-auto max-w-lg px-4 pt-12 space-y-4">
        <ErrorState
          title="GitHub authorization incomplete"
          message="The authorization link is missing a valid session identifier. Return to your workspace and try again."
        />
        <Link
          to={resolveHomeRoute(accessContext)}
          className="inline-block text-sm font-medium text-[var(--accent-primary)] hover:underline"
        >
          Back to workspace
        </Link>
      </div>
    );
  }

  if (savedWorkspaceId && grants.some((grant) => grant.workspaceId === savedWorkspaceId)) {
    return (
      <Navigate
        to={`/workspaces/${savedWorkspaceId}/repositories?githubContextId=${encodeURIComponent(contextId)}`}
        replace
      />
    );
  }

  return (
    <div className="mx-auto max-w-lg px-4 pt-12">
      <Card>
        <CardHeader>
          <CardTitle>Complete GitHub Connection</CardTitle>
        </CardHeader>
        <CardContent className="space-y-4">
          <p className="text-[13px] text-[var(--text-secondary)]">
            Choose the workspace where you want to finish connecting your GitHub repository.
          </p>

          {candidateGrants.length === 0 ? (
            <ErrorState
              title="No eligible workspaces found"
              message="You do not currently belong to a workspace with permission to connect repositories."
            />
          ) : (
            <div className="space-y-3">
              <div className="space-y-1.5">
                <Label htmlFor="github-complete-workspace">Workspace</Label>
                <Select
                  id="github-complete-workspace"
                  value={selectedWorkspaceId}
                  onChange={(e) => setSelectedWorkspaceId(e.target.value)}
                >
                  {candidateGrants.map((grant) => (
                    <option key={grant.workspaceId} value={grant.workspaceId}>
                      {formatWorkspaceLabel(grant.workspaceId, grant.workspaceName)}
                    </option>
                  ))}
                </Select>
              </div>

              <div className="flex justify-end">
                <Button
                  variant="primary"
                  disabled={!selectedWorkspaceId}
                  onClick={() =>
                    navigate(
                      `/workspaces/${selectedWorkspaceId}/repositories?githubContextId=${encodeURIComponent(contextId)}`,
                      { replace: true },
                    )
                  }
                >
                  Continue to Repositories
                </Button>
              </div>
            </div>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
