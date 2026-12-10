import type { RepositoryConnectionView } from "@/api/githubIntegrationApi";

const PENDING_CONTEXTS_KEY = "livingdocs.github.pendingContexts";

interface PendingGitHubContextEntry {
  workspaceId: string;
  expiresAt: string;
}

const EMPTY_CONNECTIONS: RepositoryConnectionView[] = [];
const connectionsByWorkspace = new Map<string, RepositoryConnectionView[]>();
const listeners = new Set<() => void>();

function notify(): void {
  for (const listener of listeners) {
    listener();
  }
}

function readPendingMap(): Record<string, PendingGitHubContextEntry> {
  try {
    const raw = window.sessionStorage.getItem(PENDING_CONTEXTS_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw) as unknown;
    return parsed && typeof parsed === "object" ? (parsed as Record<string, PendingGitHubContextEntry>) : {};
  } catch {
    return {};
  }
}

function writePendingMap(map: Record<string, PendingGitHubContextEntry>): void {
  try {
    if (Object.keys(map).length === 0) {
      window.sessionStorage.removeItem(PENDING_CONTEXTS_KEY);
    } else {
      window.sessionStorage.setItem(PENDING_CONTEXTS_KEY, JSON.stringify(map));
    }
  } catch {
    // Ignore storage unavailability (private browsing or non-DOM test contexts).
  }
}

function isNotExpired(expiresAt: string): boolean {
  const ms = Date.parse(expiresAt);
  return Number.isNaN(ms) || ms > Date.now();
}

/**
 * Records a connected repository in memory until S02 API-048 list endpoint is available.
 */
export function rememberSessionConnection(connection: RepositoryConnectionView): void {
  const existing = connectionsByWorkspace.get(connection.workspaceId) ?? EMPTY_CONNECTIONS;
  const next = [
    connection,
    ...existing.filter((item) => item.repositoryConnectionId !== connection.repositoryConnectionId),
  ];
  connectionsByWorkspace.set(connection.workspaceId, next);
  notify();
}

/**
 * Lists in-memory repository connections created during this session for a workspace.
 */
export function getSessionConnections(workspaceId: string): RepositoryConnectionView[] {
  return connectionsByWorkspace.get(workspaceId) ?? EMPTY_CONNECTIONS;
}

/**
 * Clears all session-scoped repository connections on sign out or 401 expiry.
 */
export function clearSessionConnections(): void {
  if (connectionsByWorkspace.size > 0) {
    connectionsByWorkspace.clear();
    notify();
  }
}

/**
 * Subscribes components to updates in the in-memory workspace repository connection list.
 */
export function subscribeSessionConnections(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/**
 * Persists a non-sensitive contextId -> workspaceId mapping across the GitHub OAuth redirect.
 */
export function rememberPendingGitHubContext(
  contextId: string,
  workspaceId: string,
  expiresAt: string,
): void {
  const map = readPendingMap();
  map[contextId] = { workspaceId, expiresAt };
  writePendingMap(map);
}

/**
 * Resolves the workspace associated with a returning GitHub authorization contextId.
 */
export function resolvePendingGitHubWorkspace(contextId: string): string | null {
  const map = readPendingMap();
  const entry = map[contextId];
  if (!entry || !isNotExpired(entry.expiresAt)) {
    return null;
  }
  return entry.workspaceId;
}

/**
 * Returns the newest non-expired pending contextId for a workspace, if one exists.
 */
export function getLatestPendingGitHubContext(
  workspaceId: string,
): { contextId: string; expiresAt: string } | null {
  const entries = Object.entries(readPendingMap());
  for (let i = entries.length - 1; i >= 0; i -= 1) {
    const [contextId, entry] = entries[i];
    if (entry.workspaceId === workspaceId && isNotExpired(entry.expiresAt)) {
      return { contextId, expiresAt: entry.expiresAt };
    }
  }
  return null;
}

/**
 * Removes a consumed or cancelled GitHub authorization context mapping.
 */
export function removePendingGitHubContext(contextId: string): void {
  const map = readPendingMap();
  if (contextId in map) {
    delete map[contextId];
    writePendingMap(map);
  }
}

/**
 * Clears all pending GitHub authorization mappings when ending a session.
 */
export function clearPendingGitHubContexts(): void {
  writePendingMap({});
}
