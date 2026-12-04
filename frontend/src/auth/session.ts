import { clearSelfRequestedGrants } from "@/api/client/selfRequestedGrants";
import { clearSessionDocuments } from "@/api/client/sessionDocuments";

export type SessionExpiredListener = () => void;

let accessToken: string | null = null;
const expiredListeners = new Set<SessionExpiredListener>();

/**
 * Returns the current Access JWT kept strictly in memory (never web storage).
 */
export function getAccessToken(): string | null {
  return accessToken;
}

/**
 * Stores a fresh Access JWT in memory for subsequent authenticated requests.
 */
export function setAccessToken(token: string | null): void {
  accessToken = token;
}

/**
 * Clears the in-memory Access JWT and session-scoped grant flags.
 */
export function clearSession(): void {
  accessToken = null;
  clearSelfRequestedGrants();
  clearSessionDocuments();
}

/**
 * Registers a listener notified when a protected request fails with HTTP 401.
 */
export function subscribeSessionExpired(listener: SessionExpiredListener): () => void {
  expiredListeners.add(listener);
  return () => {
    expiredListeners.delete(listener);
  };
}

/**
 * Clears the active token and alerts listeners that re-authentication is required.
 */
export function notifySessionExpired(): void {
  clearSession();
  for (const listener of expiredListeners) {
    listener();
  }
}
