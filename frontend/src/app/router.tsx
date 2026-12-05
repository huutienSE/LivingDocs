import { Navigate, Route, Routes } from "react-router-dom";
import {
  PublicOnlyRoute,
  RequireAuthRoute,
  RequireTenantOwnerRoute,
  RequireWorkspaceAccessRoute,
} from "@/auth/guards";
import { AdminOverviewPage } from "@/features/admin/AdminOverviewPage";
import { AdminSectionPlaceholder } from "@/features/admin/AdminSectionPlaceholder";
import { LoginPage } from "@/features/auth/LoginPage";
import { RegisterPage } from "@/features/auth/RegisterPage";
import { LandingPage } from "@/features/landing/LandingPage";
import { OnboardingPage } from "@/features/onboarding/OnboardingPage";
import { WorkspaceOverviewPage } from "@/features/workspace/WorkspaceOverviewPage";
import { WorkspaceSectionPlaceholder } from "@/features/workspace/WorkspaceSectionPlaceholder";
import { OnboardingShell } from "@/layouts/OnboardingShell";
import { TenantOwnerShell } from "@/layouts/TenantOwnerShell";
import { WorkspaceShell } from "@/layouts/WorkspaceShell";

/**
 * Application route tree enforcing separation between Landing, Auth, and post-login 3-Shell routes.
 */
export function AppRoutes() {
  return (
    <Routes>
      <Route element={<PublicOnlyRoute />}>
        <Route path="/" element={<LandingPage />} />
        <Route path="/login" element={<LoginPage />} />
        <Route path="/register" element={<RegisterPage />} />
      </Route>

      <Route element={<RequireAuthRoute />}>
        <Route element={<OnboardingShell />}>
          <Route path="/onboarding" element={<OnboardingPage />} />
        </Route>

        <Route element={<RequireTenantOwnerRoute />}>
          <Route path="/admin" element={<TenantOwnerShell />}>
            <Route index element={<AdminOverviewPage />} />
            <Route
              path="grants"
              element={
                <AdminSectionPlaceholder
                  title="Repository Access Queue"
                  description="Review and verify repository access requests from technical leads."
                />
              }
            />
            <Route
              path="workspaces"
              element={
                <AdminSectionPlaceholder
                  title="Workspaces"
                  description="Create workspaces and manage workspace memberships and roles."
                />
              }
            />
            <Route
              path="members"
              element={
                <AdminSectionPlaceholder
                  title="Members"
                  description="Invite organization members and manage active memberships."
                />
              }
            />
          </Route>
        </Route>

        <Route element={<RequireWorkspaceAccessRoute />}>
          <Route path="/workspaces/:workspaceId" element={<WorkspaceShell />}>
            <Route index element={<WorkspaceOverviewPage />} />
            <Route
              path="documents"
              element={
                <WorkspaceSectionPlaceholder
                  title="Documents"
                  description="Create and edit Markdown documentation drafts for your workspace."
                />
              }
            />
            <Route
              path="review"
              element={
                <WorkspaceSectionPlaceholder
                  title="Staff Review"
                  description="Inspect submitted drafts, leave comments, and pass or return reviews."
                />
              }
            />
            <Route
              path="approvals"
              element={
                <WorkspaceSectionPlaceholder
                  title="Approvals"
                  description="Perform final approval and publish verified documentation."
                />
              }
            />
            <Route
              path="repositories"
              element={
                <WorkspaceSectionPlaceholder
                  title="Repositories"
                  description="Connect GitHub repositories and track access verification status."
                />
              }
            />
          </Route>
        </Route>
      </Route>

      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}
