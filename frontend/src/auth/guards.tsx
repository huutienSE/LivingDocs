import { Navigate, Outlet, useParams } from "react-router-dom";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { describeError } from "@/api/client/problem";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";

function SessionRestoreState() {
  const { restoreError, retrySessionRestore } = useAuth();
  return (
    <div className="mx-auto max-w-lg px-4 pt-12">
      {restoreError
        ? <ErrorState title="Could not restore your session" message={describeError(restoreError)} onRetry={retrySessionRestore} />
        : <LoadingState label="Restoring your session..." />}
    </div>
  );
}

/**
 * Redirects already-authenticated users away from public landing and auth routes.
 */
export function PublicOnlyRoute() {
  const { status, accessContext } = useAuth();
  if (status === "bootstrapping" || status === "restoreFailed") return <SessionRestoreState />;
  if (status === "authenticated" && accessContext) {
    return <Navigate to={resolveHomeRoute(accessContext)} replace />;
  }
  return <Outlet />;
}

/**
 * Requires an active authenticated session and loaded access context.
 */
export function RequireAuthRoute() {
  const { status, accessContext, sessionExpired } = useAuth();
  if (status === "bootstrapping" || status === "restoreFailed") return <SessionRestoreState />;
  if (status !== "authenticated" || !accessContext) {
    const target = sessionExpired ? "/login?reason=expired" : "/login";
    return <Navigate to={target} replace />;
  }
  return <Outlet />;
}

/**
 * Restricts administrative routes to identities holding the TENANT_OWNER role.
 */
export function RequireTenantOwnerRoute() {
  const { accessContext } = useAuth();
  if (!accessContext) {
    return <Navigate to="/login" replace />;
  }
  if (!accessContext.tenantRoles.includes("TENANT_OWNER")) {
    return <Navigate to={resolveHomeRoute(accessContext)} replace />;
  }
  return <Outlet />;
}

/**
 * Restricts workspace routes to workspaces present in the user's AccessContext grants.
 */
export function RequireWorkspaceAccessRoute() {
  const { accessContext } = useAuth();
  const { workspaceId } = useParams<{ workspaceId: string }>();

  if (!accessContext) {
    return <Navigate to="/login" replace />;
  }

  const hasAccess =
    Boolean(workspaceId) &&
    accessContext.workspaceGrants.some((grant) => grant.workspaceId === workspaceId);

  if (!hasAccess) {
    return <Navigate to={resolveHomeRoute(accessContext)} replace />;
  }

  return <Outlet />;
}
