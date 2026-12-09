import * as React from "react";
import { useQueryClient } from "@tanstack/react-query";
import {
  fetchAccessContext,
  loginWithPassword,
  logoutBrowserSession,
  type AccessContext,
} from "@/api/authApi";
import {
  clearSession,
  beginSessionSignOut,
  finishSessionSignOut,
  getSessionGeneration,
  readSessionCsrf,
  setAccessToken,
  subscribeSessionExpired,
  withBrowserSessionLock,
} from "@/auth/session";
import { toApiProblem } from "@/api/client/problem";

export type AuthStatus = "anonymous" | "authenticating" | "authenticated";

export interface AuthContextValue {
  status: AuthStatus;
  accessContext: AccessContext | null;
  sessionExpired: boolean;
  isRefreshingContext: boolean;
  isSigningOut: boolean;
  signIn: (email: string, password: string) => Promise<AccessContext>;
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
  const [status, setStatus] = React.useState<AuthStatus>("anonymous");
  const [accessContext, setAccessContext] = React.useState<AccessContext | null>(null);
  const [sessionExpired, setSessionExpired] = React.useState(false);
  const [isRefreshingContext, setIsRefreshingContext] = React.useState(false);
  const [isSigningOut, setIsSigningOut] = React.useState(false);
  const sessionChannel = React.useRef<BroadcastChannel | null>(null);

  React.useEffect(() => {
    return subscribeSessionExpired(() => {
      setAccessContext(null);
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
      clearSession();
      queryClient.clear();
      setAccessContext(null);
      setSessionExpired(false);
      setStatus("anonymous");
    };
    return () => {
      sessionChannel.current = null;
      channel.close();
    };
  }, [queryClient]);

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
      signIn,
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
      signIn,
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
