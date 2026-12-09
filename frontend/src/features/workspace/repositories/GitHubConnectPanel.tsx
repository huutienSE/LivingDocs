import * as React from "react";
import { useMutation, useQuery } from "@tanstack/react-query";
import { ExternalLink, GitBranch, RefreshCw } from "lucide-react";
import { ApiProblemError, describeError } from "@/api/client/problem";
import {
  getLatestPendingGitHubContext,
  getSessionConnections,
  rememberPendingGitHubContext,
  rememberSessionConnection,
  removePendingGitHubContext,
  subscribeSessionConnections,
} from "@/api/client/sessionConnections";
import {
  cancelGitHubAuthorizationContext,
  connectWorkspaceRepository,
  getGitHubAuthorization,
  listGitHubInstallations,
  listGitHubRepositories,
  startGitHubAuthorizationContext,
} from "@/api/githubIntegrationApi";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { formatWorkflowLabel, statusTone } from "@/lib/format";

export interface GitHubConnectPanelProps {
  workspaceId: string;
  initialContextId?: string | null;
  onClearContextParam?: () => void;
  onRequestGrantForConnection: (repositoryConnectionId: string) => void;
  onRedirect?: (url: string) => void;
}

const STALE_CONTEXT_CODES = new Set([
  "AUTHORIZATION_CONTEXT_NOT_FOUND",
  "AUTHORIZATION_CONTEXT_EXPIRED",
  "AUTHORIZATION_CONTEXT_CONSUMED",
  "GITHUB_REAUTHORIZATION_REQUIRED",
  "AUTHORIZATION_CONFIGURATION_CHANGED",
]);

/**
 * Guided GitHub App authorization, installation/repository discovery, and workspace repository connection card.
 */
export function GitHubConnectPanel({
  workspaceId,
  initialContextId,
  onClearContextParam,
  onRequestGrantForConnection,
  onRedirect,
}: GitHubConnectPanelProps) {
  const { refreshAccessContext } = useAuth();

  const [activeContextId, setActiveContextId] = React.useState<string | null>(
    () => initialContextId || getLatestPendingGitHubContext(workspaceId)?.contextId || null,
  );
  const [installationPage, setInstallationPage] = React.useState(1);
  const [selectedInstallation, setSelectedInstallation] = React.useState<{
    installationId: string;
    accountLogin: string;
    page: number;
  } | null>(null);
  const [repositoryPage, setRepositoryPage] = React.useState(1);
  const [selectedRepo, setSelectedRepo] = React.useState<{
    repositoryId: string;
    fullName: string;
  } | null>(null);
  const [banner, setBanner] = React.useState<{
    variant: "success" | "danger" | "info";
    text: string;
  } | null>(null);

  React.useEffect(() => {
    setActiveContextId(
      initialContextId || getLatestPendingGitHubContext(workspaceId)?.contextId || null,
    );
    setInstallationPage(1);
    setSelectedInstallation(null);
    setRepositoryPage(1);
    setSelectedRepo(null);
  }, [workspaceId, initialContextId]);

  const subscribeConnections = React.useCallback(
    (onStoreChange: () => void) => subscribeSessionConnections(onStoreChange),
    [],
  );
  const sessionConnections = React.useSyncExternalStore(
    subscribeConnections,
    () => getSessionConnections(workspaceId),
    () => [],
  );

  const authQuery = useQuery({
    queryKey: queryKeys.githubAuthorization(
      workspaceId,
      activeContextId ?? undefined,
      selectedInstallation?.installationId,
      selectedInstallation?.page,
    ),
    queryFn: () =>
      getGitHubAuthorization({
        workspaceId,
        authorizationContextId: activeContextId ?? undefined,
        installationId: selectedInstallation?.installationId,
        installationPage: selectedInstallation?.page,
      }),
    enabled: Boolean(workspaceId),
    retry: false,
  });

  const isAuthorized = Boolean(activeContextId) && authQuery.data?.context.status === "AUTHORIZED";

  const installationsQuery = useQuery({
    queryKey: queryKeys.githubInstallations(activeContextId ?? "", installationPage),
    queryFn: () => listGitHubInstallations(activeContextId ?? "", installationPage),
    enabled: Boolean(activeContextId) && isAuthorized,
  });

  const repositoriesQuery = useQuery({
    queryKey: queryKeys.githubRepositories(
      activeContextId ?? "",
      selectedInstallation?.installationId ?? "",
      repositoryPage,
    ),
    queryFn: () =>
      listGitHubRepositories(
        activeContextId ?? "",
        selectedInstallation?.installationId ?? "",
        repositoryPage,
      ),
    enabled: Boolean(activeContextId) && isAuthorized && Boolean(selectedInstallation),
  });

  const resetContextState = React.useCallback(
    (contextIdToRemove?: string | null) => {
      if (contextIdToRemove) {
        removePendingGitHubContext(contextIdToRemove);
      }
      setActiveContextId(null);
      setInstallationPage(1);
      setSelectedInstallation(null);
      setRepositoryPage(1);
      setSelectedRepo(null);
      onClearContextParam?.();
    },
    [onClearContextParam],
  );

  const startMutation = useMutation({
    mutationFn: () => startGitHubAuthorizationContext(workspaceId),
    onMutate: () => {
      setBanner(null);
    },
    onSuccess: (res) => {
      rememberPendingGitHubContext(res.contextId, workspaceId, res.expiresAt);
      setActiveContextId(res.contextId);
      const redirect = onRedirect ?? ((url: string) => window.location.assign(url));
      redirect(res.authorizationUrl);
    },
    onError: (err) => {
      if (isAuthzErrorRequiringRefresh(err)) {
        void refreshAccessContext();
      }
      setBanner({ variant: "danger", text: describeError(err) });
    },
  });

  const cancelMutation = useMutation({
    mutationFn: (contextId: string) => cancelGitHubAuthorizationContext(contextId),
    onMutate: () => {
      setBanner(null);
    },
    onSuccess: (_data, contextId) => {
      resetContextState(contextId);
      setBanner({ variant: "info", text: "GitHub authorization session cancelled." });
    },
    onError: (err) => {
      if (err instanceof ApiProblemError && STALE_CONTEXT_CODES.has(err.code)) {
        resetContextState(activeContextId);
      }
      setBanner({ variant: "danger", text: describeError(err) });
    },
  });

  const connectMutation = useMutation({
    mutationFn: () => {
      if (!activeContextId || !selectedInstallation || !selectedRepo) {
        throw new Error("Select a GitHub installation and repository before connecting.");
      }
      return connectWorkspaceRepository(workspaceId, {
        authorizationContextId: activeContextId,
        installationId: selectedInstallation.installationId,
        installationPage: selectedInstallation.page,
        githubRepositoryId: selectedRepo.repositoryId,
        repositoryPage,
      });
    },
    onMutate: () => {
      setBanner(null);
    },
    onSuccess: (result) => {
      rememberSessionConnection(result.connection);
      resetContextState(activeContextId);
      const name = result.connection.repositoryFullName;
      setBanner({
        variant: "success",
        text: result.reused
          ? `${name} is already connected to this workspace.`
          : `Connected ${name}.`,
      });
    },
    onError: (err) => {
      if (err instanceof ApiProblemError && STALE_CONTEXT_CODES.has(err.code)) {
        resetContextState(activeContextId);
      }
      if (isAuthzErrorRequiringRefresh(err)) {
        void refreshAccessContext();
      }
      setBanner({ variant: "danger", text: describeError(err) });
    },
  });

  const auth = authQuery.data;
  const isConfigUnavailable =
    authQuery.isError &&
    authQuery.error instanceof ApiProblemError &&
    authQuery.error.code === "GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE";
  const isStaleContextQueryError =
    authQuery.isError &&
    Boolean(activeContextId) &&
    authQuery.error instanceof ApiProblemError &&
    STALE_CONTEXT_CODES.has(authQuery.error.code);

  React.useEffect(() => {
    if (!isStaleContextQueryError || !activeContextId) {
      return;
    }
    setBanner({ variant: "info", text: describeError(authQuery.error) });
    resetContextState(activeContextId);
  }, [isStaleContextQueryError, activeContextId, authQuery.error, resetContextState]);

  const verificationStatus = auth?.verification.status;
  const missingPermissions = auth?.verification.missingPermissions ?? [];

  return (
    <Card>
      <CardHeader className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-2">
          <GitBranch className="h-4 w-4 text-[var(--text-secondary)]" aria-hidden="true" />
          <CardTitle>Connect GitHub Repository</CardTitle>
          {verificationStatus ? (
            <Lozenge tone={statusTone(verificationStatus)}>
              {formatWorkflowLabel(verificationStatus)}
            </Lozenge>
          ) : null}
        </div>

        <Button
          size="sm"
          onClick={() => void authQuery.refetch()}
          disabled={authQuery.isFetching}
        >
          <RefreshCw
            className={authQuery.isFetching ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
            aria-hidden="true"
          />
          Refresh
        </Button>
      </CardHeader>

      <CardContent className="space-y-4">
        {banner ? <Alert variant={banner.variant}>{banner.text}</Alert> : null}

        {authQuery.isLoading || isStaleContextQueryError ? (
          <LoadingState label="Checking GitHub integration..." />
        ) : isConfigUnavailable ? (
          <Alert variant="info">{describeError(authQuery.error)}</Alert>
        ) : authQuery.isError ? (
          <ErrorState
            message={describeError(authQuery.error)}
            onRetry={() => void authQuery.refetch()}
          />
        ) : auth ? (
          <>
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-2.5 text-xs">
              <div className="space-y-0.5">
                <div className="font-semibold text-[var(--text-primary)]">{auth.app.name}</div>
                <div className="text-[var(--text-secondary)]">
                  Authorize your GitHub account, install the app on target repositories, then connect a repository to this workspace.
                </div>
              </div>

              <div className="flex flex-wrap items-center gap-2">
                <a
                  href={auth.app.installationUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="inline-flex h-8 items-center gap-1.5 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-3 text-xs font-medium text-[var(--text-primary)] hover:bg-[var(--bg-subtle)]"
                >
                  Install GitHub App
                  <ExternalLink className="h-3 w-3" aria-hidden="true" />
                </a>

                <Button
                  variant="primary"
                  size="sm"
                  disabled={startMutation.isPending}
                  onClick={() => startMutation.mutate()}
                >
                  {startMutation.isPending ? "Starting..." : "Authorize with GitHub"}
                </Button>

                {activeContextId ? (
                  <Button
                    size="sm"
                    disabled={cancelMutation.isPending}
                    onClick={() => cancelMutation.mutate(activeContextId)}
                  >
                    {cancelMutation.isPending ? "Cancelling..." : "Cancel Authorization"}
                  </Button>
                ) : null}
              </div>
            </div>

            {verificationStatus === "VERIFIED_INSUFFICIENT" ||
            verificationStatus === "INSTALLATION_SUSPENDED" ? (
              <Alert variant="danger">
                <div className="space-y-1">
                  <p>
                    {verificationStatus === "INSTALLATION_SUSPENDED"
                      ? "The selected GitHub App installation is suspended. Unsuspend it on GitHub before connecting repositories."
                      : "The selected GitHub App installation is missing required permissions."}
                  </p>
                  {missingPermissions.length > 0 ? (
                    <p className="text-xs">
                      Missing:{" "}
                      {missingPermissions
                        .map((perm) => `${perm.name} (${perm.level})`)
                        .join(", ")}
                    </p>
                  ) : null}
                  <a
                    href={auth.app.installationUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex items-center gap-1 text-xs font-medium underline"
                  >
                    Update GitHub App installation
                    <ExternalLink className="h-3 w-3" aria-hidden="true" />
                  </a>
                </div>
              </Alert>
            ) : null}

            {isAuthorized && activeContextId ? (
              <div className="grid gap-4 md:grid-cols-2">
                <div className="space-y-2 rounded-[4px] border border-[var(--border-default)] p-3">
                  <div className="flex items-center justify-between">
                    <h3 className="text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
                      1. Select GitHub Installation
                    </h3>
                    <span className="text-xs text-[var(--text-muted)]">Page {installationPage}</span>
                  </div>

                  {installationsQuery.isLoading ? (
                    <LoadingState label="Loading installations..." />
                  ) : installationsQuery.isError ? (
                    <ErrorState
                      message={describeError(installationsQuery.error)}
                      onRetry={() => void installationsQuery.refetch()}
                    />
                  ) : (installationsQuery.data?.items.length ?? 0) === 0 ? (
                    <EmptyState
                      title="No GitHub App installations found"
                      description="Install the GitHub App on your account or organization, then refresh."
                    />
                  ) : (
                    <div className="space-y-1.5">
                      {installationsQuery.data?.items.map((item) => {
                        const checked =
                          selectedInstallation?.installationId === item.installationId &&
                          selectedInstallation.page === installationPage;
                        return (
                          <label
                            key={item.installationId}
                            className={`flex items-center justify-between gap-2 rounded-[4px] border px-2.5 py-2 text-xs ${
                              item.suspended
                                ? "cursor-not-allowed border-[var(--border-hairline)] bg-[var(--bg-canvas)] text-[var(--text-muted)]"
                                : checked
                                  ? "cursor-pointer border-[var(--accent-primary)] bg-[var(--accent-tint)]"
                                  : "cursor-pointer border-[var(--border-default)] hover:bg-[var(--bg-subtle)]"
                            }`}
                          >
                            <span className="flex items-center gap-2">
                              <input
                                type="radio"
                                name="github-installation"
                                checked={checked}
                                disabled={item.suspended}
                                onChange={() => {
                                  setSelectedInstallation({
                                    installationId: item.installationId,
                                    accountLogin: item.accountLogin,
                                    page: installationPage,
                                  });
                                  setRepositoryPage(1);
                                  setSelectedRepo(null);
                                }}
                              />
                              <span className="font-medium text-[var(--text-primary)]">
                                {item.accountLogin}
                              </span>
                            </span>
                            {item.suspended ? (
                              <Lozenge tone="danger">Suspended</Lozenge>
                            ) : (
                              <span className="text-[var(--text-muted)]">
                                {formatWorkflowLabel(item.repositorySelection)}
                              </span>
                            )}
                          </label>
                        );
                      })}
                    </div>
                  )}

                  <div className="flex items-center justify-between border-t border-[var(--border-hairline)] pt-2">
                    <Button
                      size="sm"
                      disabled={installationPage <= 1 || installationsQuery.isFetching}
                      onClick={() => {
                        setInstallationPage((p) => Math.max(1, p - 1));
                        setSelectedInstallation(null);
                        setRepositoryPage(1);
                        setSelectedRepo(null);
                      }}
                    >
                      Previous
                    </Button>
                    <Button
                      size="sm"
                      disabled={!installationsQuery.data?.hasNext || installationsQuery.isFetching}
                      onClick={() => {
                        setInstallationPage((p) => p + 1);
                        setSelectedInstallation(null);
                        setRepositoryPage(1);
                        setSelectedRepo(null);
                      }}
                    >
                      Next
                    </Button>
                  </div>
                </div>

                <div className="space-y-2 rounded-[4px] border border-[var(--border-default)] p-3">
                  <div className="flex items-center justify-between">
                    <h3 className="text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
                      2. Select Repository
                    </h3>
                    {selectedInstallation ? (
                      <span className="text-xs text-[var(--text-muted)]">Page {repositoryPage}</span>
                    ) : null}
                  </div>

                  {!selectedInstallation ? (
                    <p className="py-6 text-center text-xs text-[var(--text-muted)]">
                      Choose an installation to browse accessible repositories.
                    </p>
                  ) : repositoriesQuery.isLoading ? (
                    <LoadingState label="Loading repositories..." />
                  ) : repositoriesQuery.isError ? (
                    <ErrorState
                      message={describeError(repositoriesQuery.error)}
                      onRetry={() => void repositoriesQuery.refetch()}
                    />
                  ) : (repositoriesQuery.data?.items.length ?? 0) === 0 ? (
                    <EmptyState
                      title="No readable repositories on this page"
                      description="Check the repository selection in your GitHub App installation settings."
                    />
                  ) : (
                    <div className="space-y-1.5">
                      {repositoriesQuery.data?.items.map((repo) => {
                        const checked = selectedRepo?.repositoryId === repo.repositoryId;
                        return (
                          <label
                            key={repo.repositoryId}
                            className={`flex items-center justify-between gap-2 rounded-[4px] border px-2.5 py-2 text-xs ${
                              !repo.canRead
                                ? "cursor-not-allowed border-[var(--border-hairline)] bg-[var(--bg-canvas)] text-[var(--text-muted)]"
                                : checked
                                  ? "cursor-pointer border-[var(--accent-primary)] bg-[var(--accent-tint)]"
                                  : "cursor-pointer border-[var(--border-default)] hover:bg-[var(--bg-subtle)]"
                            }`}
                          >
                            <span className="flex items-center gap-2">
                              <input
                                type="radio"
                                name="github-repository"
                                checked={checked}
                                disabled={!repo.canRead}
                                onChange={() =>
                                  setSelectedRepo({
                                    repositoryId: repo.repositoryId,
                                    fullName: repo.fullName,
                                  })
                                }
                              />
                              <span className="font-mono-meta text-[var(--text-primary)]">
                                {repo.fullName}
                              </span>
                            </span>
                          </label>
                        );
                      })}
                    </div>
                  )}

                  <div className="flex items-center justify-between border-t border-[var(--border-hairline)] pt-2">
                    <div className="flex items-center gap-2">
                      <Button
                        size="sm"
                        disabled={
                          !selectedInstallation ||
                          repositoryPage <= 1 ||
                          repositoriesQuery.isFetching
                        }
                        onClick={() => {
                          setRepositoryPage((p) => Math.max(1, p - 1));
                          setSelectedRepo(null);
                        }}
                      >
                        Previous
                      </Button>
                      <Button
                        size="sm"
                        disabled={
                          !selectedInstallation ||
                          !repositoriesQuery.data?.hasNext ||
                          repositoriesQuery.isFetching
                        }
                        onClick={() => {
                          setRepositoryPage((p) => p + 1);
                          setSelectedRepo(null);
                        }}
                      >
                        Next
                      </Button>
                    </div>

                    <Button
                      variant="primary"
                      size="sm"
                      disabled={!selectedRepo || connectMutation.isPending}
                      onClick={() => connectMutation.mutate()}
                    >
                      {connectMutation.isPending ? "Connecting..." : "Connect Repository"}
                    </Button>
                  </div>
                </div>
              </div>
            ) : null}
          </>
        ) : null}

        {sessionConnections.length > 0 ? (
          <div className="space-y-2 border-t border-[var(--border-hairline)] pt-3">
            <h3 className="text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
              Connected in This Session ({sessionConnections.length})
            </h3>
            <div className="divide-y divide-[var(--border-hairline)] rounded-[4px] border border-[var(--border-default)]">
              {sessionConnections.map((conn) => (
                <div
                  key={conn.repositoryConnectionId}
                  className="flex flex-wrap items-center justify-between gap-3 px-3 py-2 text-xs"
                >
                  <div className="flex flex-wrap items-center gap-2.5">
                    <span className="font-medium text-[var(--text-primary)]">
                      {conn.repositoryFullName}
                    </span>
                    {conn.defaultBranch ? (
                      <span className="font-mono-meta text-[var(--text-muted)]">
                        {conn.defaultBranch}
                      </span>
                    ) : null}
                    <Lozenge tone={statusTone(conn.status)}>{formatWorkflowLabel(conn.status)}</Lozenge>
                    <CopyableId value={conn.repositoryConnectionId} />
                  </div>

                  <Button
                    size="sm"
                    onClick={() => onRequestGrantForConnection(conn.repositoryConnectionId)}
                  >
                    Request Access
                  </Button>
                </div>
              ))}
            </div>
          </div>
        ) : null}
      </CardContent>
    </Card>
  );
}
