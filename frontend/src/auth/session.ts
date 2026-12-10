import { clearSelfRequestedGrants } from "@/api/client/selfRequestedGrants";
import { clearPendingGitHubContexts, clearSessionConnections } from "@/api/client/sessionConnections";
import { clearSessionDocuments } from "@/api/client/sessionDocuments";

export type SessionExpiredListener = () => void;

let accessToken: string | null = null;
let sessionGeneration = 0;
let signingOut = false;
let refreshRequest: (() => Promise<string>) | null = null;
let refreshing: Promise<string | null> | null = null;
const expiredListeners = new Set<SessionExpiredListener>();

export function readSessionCsrf(): string | null {
  return document.cookie.split(";").map((cookie) => cookie.trim())
    .find((cookie) => cookie.startsWith("ld_csrf="))?.slice("ld_csrf=".length) || null;
}

export function canRestoreBrowserSession(): boolean {
  return typeof navigator.locks?.request === "function" && Boolean(readSessionCsrf());
}

export async function withBrowserSessionLock<T>(operation: () => Promise<T>): Promise<T> {
  return typeof navigator.locks?.request === "function"
    ? navigator.locks.request("livingdocs-browser-session", operation)
    : operation();
}

export function getSessionGeneration(): number {
  return sessionGeneration;
}

export function configureSessionRefresh(request: () => Promise<string>): () => void {
  refreshRequest = request;
  return () => {
    if (refreshRequest === request) refreshRequest = null;
  };
}

export function refreshSessionAccessToken(): Promise<string | null> {
  if (signingOut || !refreshRequest || !canRestoreBrowserSession()) return Promise.resolve(null);
  if (refreshing) return refreshing;

  const request = refreshRequest;
  const generation = sessionGeneration;
  const pending = withBrowserSessionLock(async () => {
    if (generation !== sessionGeneration || !readSessionCsrf()) return null;
    const token = await request();
    if (generation !== sessionGeneration) return null;
    setAccessToken(token);
    return token;
  }).finally(() => {
    if (refreshing === pending) refreshing = null;
  });
  refreshing = pending;
  return pending;
}

export function beginSessionSignOut(): boolean {
  if (signingOut) return false;
  signingOut = true;
  sessionGeneration += 1;
  refreshing = null;
  return true;
}

export function finishSessionSignOut(): void {
  signingOut = false;
}

export function isSessionSigningOut(): boolean {
  return signingOut;
}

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
  sessionGeneration += 1;
  refreshing = null;
  accessToken = null;
  clearSelfRequestedGrants();
  clearSessionDocuments();
  clearSessionConnections();
  clearPendingGitHubContexts();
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
