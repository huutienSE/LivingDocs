export interface SessionDocumentEntry {
  documentId: string;
  workspaceId: string;
  collectionId: string;
  repositoryConnectionId: string | null;
  title: string;
  status: string;
  latestVersionId?: string | null;
}

const EMPTY_DOCUMENTS: SessionDocumentEntry[] = [];
const documentsByWorkspace = new Map<string, SessionDocumentEntry[]>();
const listeners = new Set<() => void>();

function notify(): void {
  for (const listener of listeners) {
    listener();
  }
}

/**
 * Records or updates a workspace document in memory until S04 API-099 list endpoint is available.
 */
export function rememberSessionDocument(entry: SessionDocumentEntry): void {
  const existing = documentsByWorkspace.get(entry.workspaceId) ?? EMPTY_DOCUMENTS;
  const current = existing[0];
  if (
    current &&
    current.documentId === entry.documentId &&
    current.title === entry.title &&
    current.status === entry.status &&
    current.latestVersionId === entry.latestVersionId
  ) {
    return;
  }
  const next = [entry, ...existing.filter((item) => item.documentId !== entry.documentId)];
  documentsByWorkspace.set(entry.workspaceId, next);
  notify();
}

/**
 * Lists in-memory session documents for a workspace, newest first.
 */
export function getSessionDocuments(workspaceId: string): SessionDocumentEntry[] {
  return documentsByWorkspace.get(workspaceId) ?? EMPTY_DOCUMENTS;
}

/**
 * Clears all session-scoped document entries on sign out or 401 session expiry.
 */
export function clearSessionDocuments(): void {
  if (documentsByWorkspace.size > 0) {
    documentsByWorkspace.clear();
    notify();
  }
}

/**
 * Subscribes components to updates in the in-memory workspace document list.
 */
export function subscribeSessionDocuments(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
