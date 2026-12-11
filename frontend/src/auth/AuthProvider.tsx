import * as React from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  fetchAccessContext,
  completeOAuthLogin,
  loginWithPassword,
  logoutBrowserSession,
  refreshBrowserSession,
  type AccessContext,
} from "@/api/authApi";
import {
  clearSession,
  beginSessionSignOut,
  canRestoreBrowserSession,
  configureSessionRefresh,
  finishSessionSignOut,
  getAccessToken,
  getSessionGeneration,
  readSessionCsrf,
  refreshSessionAccessToken,
  setAccessToken,
  subscribeSessionExpired,
  withBrowserSessionLock,
} from "@/auth/session";
import { ApiProblemError, toApiProblem } from "@/api/client/problem";

export type AuthStatus = "anonymous" | "authenticating" | "authenticated" | "bootstrapping" | "restoreFailed";

export interface AuthContextValue {
  status: AuthStatus;
  accessContext: AccessContext | null;
  sessionExpired: boolean;
  isRefreshingContext: boolean;
  isSigningOut: boolean;
  restoreError: ApiProblemError | null;
  restoreRetryBlocked: boolean;
  retrySessionRestore: () => void;
  abandonSessionRestore: () => void;
  signIn: (email: string, password: string) => Promise<AccessContext>;
  completeOAuthSignIn: () => Promise<AccessContext>;
  signOut: () => Promise<void>;
  refreshAccessContext: () => Promise<AccessContext | null>;
  clearExpiredNotice: () => void;
}

const AuthContext = React.createContext<AuthContextValue | null>(null);

export const ACCESS_CONTEXT_QUERY_KEY = ["auth", "access-context"] as const;

/**
 * Resolves the post-login landing path based strictly on the current AccessContext snapshot.
 */
export function resolveHomeRoute(ctx: AccessContext): string {
  if (ctx.tenantId === null && canReadPlatformQueue(ctx)) return PLATFORM_QUEUE_ROUTE;
  return resolveTenantHomeRoute(ctx);
}

export const PLATFORM_QUEUE_ROUTE = "/platform/provisioning-requests";

export function canReadPlatformQueue(context: AccessContext | null): boolean {
  return context?.platformAuthority?.permissions.includes("PLATFORM_PROVISIONING_REQUEST_READ") ?? false;
}

export function resolveTenantHomeRoute(ctx: AccessContext): string {
  if (ctx.tenantId === null) {
    return "/onboarding";
  }
  if (ctx.tenantRoles.includes("TENANT_OWNER")) {
    return "/admin";
  }
  if (ctx.workspaceGrants.length > 0) {
    return `/workspaces/${ctx.workspaceGrants[0].workspaceId}`;
  }
  return "/onboarding";
}

/**
 * Provides in-memory session state, access context synchronization, and safe sign-out.
 */
export function AuthProvider({ children }: { children: React.ReactNode }) {
  const queryClient = useQueryClient();
  const [status, setStatus] = React.useState<AuthStatus>(
    () => window.location.pathname !== "/auth/oauth/complete" && canRestoreBrowserSession() ? "bootstrapping" : "anonymous",
  );
  const [accessContext, setAccessContext] = React.useState<AccessContext | null>(null);
  const [sessionExpired, setSessionExpired] = React.useState(false);
  const [isRefreshingContext, setIsRefreshingContext] = React.useState(false);
  const [isSigningOut, setIsSigningOut] = React.useState(false);
  const [restoreError, setRestoreError] = React.useState<ApiProblemError | null>(null);
  const [restoreRetryAt, setRestoreRetryAt] = React.useState(0);
  const sessionChannel = React.useRef<BroadcastChannel | null>(null);
  const restoring = React.useRef(false);

  React.useEffect(() => {
    if (!restoreRetryAt) return;
    const timer = window.setTimeout(() => setRestoreRetryAt(0), restoreRetryAt - Date.now());
    return () => window.clearTimeout(timer);
  }, [restoreRetryAt]);

  const abandonSessionRestore = React.useCallback(() => {
    clearSession();
    queryClient.clear();
    setAccessContext(null);
    setRestoreError(null);
    setRestoreRetryAt(0);
    setSessionExpired(false);
    setStatus("anonymous");
  }, [queryClient]);

  React.useEffect(() => {
    return subscribeSessionExpired(() => {
      setAccessContext(null);
      setRestoreError(null);
      setStatus("anonymous");
      setSessionExpired(true);
      queryClient.clear();
    });
  }, [queryClient]);

  React.useEffect(() => {
    if (typeof BroadcastChannel !== "function") return;
    const channel = new BroadcastChannel("livingdocs-session");
    sessionChannel.current = channel;
    channel.onmessage = ({ data }) => {
      if (data !== "LOGGED_OUT") return;
      abandonSessionRestore();
    };
    return () => {
      sessionChannel.current = null;
      channel.close();
    };
  }, [abandonSessionRestore]);

  const restoreSession = React.useCallback(async () => {
    if (restoring.current) return;
    restoring.current = true;
    setRestoreError(null);
    setStatus("bootstrapping");
    const generation = getSessionGeneration();
    try {
      const token = getAccessToken() ?? await refreshSessionAccessToken();
      if (generation !== getSessionGeneration()) return;
      if (!token) {
        setStatus("anonymous");
        return;
      }
      const context = await fetchAccessContext(true);
      if (generation !== getSessionGeneration()) return;
      queryClient.setQueryData(ACCESS_CONTEXT_QUERY_KEY, context);
      setAccessContext(context);
      setStatus("authenticated");
    } catch (error) {
      if (generation !== getSessionGeneration()) return;
      const problem = toApiProblem(error);
      if (problem.status === 401 || problem.status === 403) {
        clearSession();
        queryClient.clear();
        setStatus("anonymous");
      } else {
        setRestoreRetryAt(problem.retryAfterSeconds ? Date.now() + problem.retryAfterSeconds * 1000 : 0);
        setRestoreError(problem);
        setStatus("restoreFailed");
      }
    } finally {
      restoring.current = false;
    }
  }, [queryClient]);

  React.useEffect(() => {
    const disconnect = configureSessionRefresh(refreshBrowserSession);
    if (window.location.pathname !== "/auth/oauth/complete" && canRestoreBrowserSession()) void restoreSession();
    return disconnect;
  }, [restoreSession]);

  const signIn = React.useCallback(
    async (email: string, password: string): Promise<AccessContext> => {
      setStatus("authenticating");
      setSessionExpired(false);
      clearSession();
      const generation = getSessionGeneration();

      try {
        const login = await withBrowserSessionLock(() => loginWithPassword({ email, password }));
        if (generation !== getSessionGeneration()) throw new Error("Your session changed.");
        setAccessToken(login.accessToken);
        const context = await fetchAccessContext();
        if (generation !== getSessionGeneration()) throw new Error("Your session changed.");
        queryClient.setQueryData(ACCESS_CONTEXT_QUERY_KEY, context);
        setAccessContext(context);
        setStatus("authenticated");
        return context;
      } catch (error) {
        if (generation === getSessionGeneration()) {
          clearSession();
          queryClient.clear();
          setAccessContext(null);
          setStatus("anonymous");
        }
        throw error;
      }
    },
    [queryClient],
  );

  const completeOAuthSignIn = React.useCallback(async (): Promise<AccessContext> => {
    setStatus("authenticating");
    setSessionExpired(false);
    clearSession();
    queryClient.clear();
    const generation = getSessionGeneration();
    try {
      const result = await withBrowserSessionLock(completeOAuthLogin);
      if (generation !== getSessionGeneration()) throw new ApiProblemError({ status: 0, code: "SESSION_CHANGED" });
      setAccessToken(result.accessToken);
      const context = await fetchAccessContext();
      if (generation !== getSessionGeneration()) throw new ApiProblemError({ status: 0, code: "SESSION_CHANGED" });
      queryClient.setQueryData(ACCESS_CONTEXT_QUERY_KEY, context);
      setAccessContext(context);
      setStatus("authenticated");
      return context;
    } catch (error) {
      if (generation === getSessionGeneration()) {
        clearSession();
        queryClient.clear();
        setAccessContext(null);
        setStatus("anonymous");
      }
      throw error;
    }
  }, [queryClient]);

  const signOut = React.useCallback(async () => {
    if (!beginSessionSignOut()) return;
    setIsSigningOut(true);
    try {
      await withBrowserSessionLock(async () => {
        if (!readSessionCsrf()) return;
        try {
          await logoutBrowserSession();
        } catch (error) {
          if (toApiProblem(error).status !== 401) throw error;
        }
      });
      clearSession();
      queryClient.clear();
      setAccessContext(null);
      setSessionExpired(false);
      setStatus("anonymous");
      sessionChannel.current?.postMessage("LOGGED_OUT");
    } finally {
      finishSessionSignOut();
      setIsSigningOut(false);
    }
  }, [queryClient]);

  const refreshAccessContext = React.useCallback(async (): Promise<AccessContext | null> => {
    setIsRefreshingContext(true);
    const generation = getSessionGeneration();
    try {
      const context = await fetchAccessContext();
      if (generation !== getSessionGeneration()) return null;
      queryClient.setQueryData(ACCESS_CONTEXT_QUERY_KEY, context);
      setAccessContext(context);
      setStatus("authenticated");
      return context;
    } finally {
      setIsRefreshingContext(false);
    }
  }, [queryClient]);

  const clearExpiredNotice = React.useCallback(() => {
    setSessionExpired(false);
  }, []);

  const value = React.useMemo<AuthContextValue>(
    () => ({
      status,
      accessContext,
      sessionExpired,
      isRefreshingContext,
      isSigningOut,
      restoreError,
      restoreRetryBlocked: restoreRetryAt > 0,
      retrySessionRestore: () => {
        if (Date.now() >= restoreRetryAt) void restoreSession();
      },
      abandonSessionRestore,
      signIn,
      completeOAuthSignIn,
      signOut,
      refreshAccessContext,
      clearExpiredNotice,
    }),
    [
      status,
      accessContext,
      sessionExpired,
      isRefreshingContext,
      isSigningOut,
      restoreError,
      restoreRetryAt,
      restoreSession,
      abandonSessionRestore,
      signIn,
      completeOAuthSignIn,
      signOut,
      refreshAccessContext,
      clearExpiredNotice,
    ],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

/**
 * Reads the active AuthContext, throwing clearly if called outside AuthProvider.
 */
export function useAuth(): AuthContextValue {
  const ctx = React.useContext(AuthContext);
  if (!ctx) {
    throw new Error("useAuth must be used within an AuthProvider.");
  }
  return ctx;
}
