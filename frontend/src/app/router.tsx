import { Navigate, Route, Routes } from "react-router-dom";
import {
  PublicOnlyRoute,
  RequireAuthRoute,
  RequirePlatformAdminRoute,
  RequireTenantOwnerRoute,
  RequireWorkspaceAccessRoute,
} from "@/auth/guards";
import { AdminOverviewPage } from "@/features/admin/AdminOverviewPage";
import { AdminGrantsPage } from "@/features/admin/grants/AdminGrantsPage";
import { AdminMembersPage } from "@/features/admin/members/AdminMembersPage";
import { AdminWorkspaceDetailPage } from "@/features/admin/workspaces/AdminWorkspaceDetailPage";
import { AdminWorkspacesPage } from "@/features/admin/workspaces/AdminWorkspacesPage";
import { LoginPage } from "@/features/auth/LoginPage";
import { RegisterPage } from "@/features/auth/RegisterPage";
import { LandingPage } from "@/features/landing/LandingPage";
import { OnboardingPage } from "@/features/onboarding/OnboardingPage";
import { WorkspaceApprovalsPage } from "@/features/workspace/approvals/WorkspaceApprovalsPage";
import { WorkspaceDocumentsPage } from "@/features/workspace/documents/WorkspaceDocumentsPage";
import { AnalysisJobsPage } from "@/features/workspace/intelligence/AnalysisJobsPage";
import { DriftIssuesPage } from "@/features/workspace/intelligence/DriftIssuesPage";
import { GitHubAuthCompletePage } from "@/features/workspace/repositories/GitHubAuthCompletePage";
import { WorkspaceRepositoriesPage } from "@/features/workspace/repositories/WorkspaceRepositoriesPage";
import { WorkspaceReviewPage } from "@/features/workspace/review/WorkspaceReviewPage";
import { WorkspaceOverviewPage } from "@/features/workspace/WorkspaceOverviewPage";
import { OnboardingShell } from "@/layouts/OnboardingShell";
import { PlatformAdminShell } from "@/layouts/PlatformAdminShell";
import { PlatformProvisioningRequestsPage } from "@/features/platform/PlatformProvisioningRequestsPage";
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
        <Route path="/integrations/github/complete" element={<GitHubAuthCompletePage />} />

        <Route element={<OnboardingShell />}>
          <Route path="/onboarding" element={<OnboardingPage />} />
        </Route>

        <Route element={<RequirePlatformAdminRoute />}>
          <Route path="/platform" element={<PlatformAdminShell />}>
            <Route index element={<Navigate to="provisioning-requests" replace />} />
            <Route path="provisioning-requests" element={<PlatformProvisioningRequestsPage />} />
          </Route>
        </Route>

        <Route element={<RequireTenantOwnerRoute />}>
          <Route path="/admin" element={<TenantOwnerShell />}>
            <Route index element={<AdminOverviewPage />} />
            <Route path="grants" element={<AdminGrantsPage />} />
            <Route path="workspaces" element={<AdminWorkspacesPage />} />
            <Route path="workspaces/:workspaceId" element={<AdminWorkspaceDetailPage />} />
            <Route path="members" element={<AdminMembersPage />} />
          </Route>
        </Route>

        <Route element={<RequireWorkspaceAccessRoute />}>
          <Route path="/workspaces/:workspaceId" element={<WorkspaceShell />}>
            <Route index element={<WorkspaceOverviewPage />} />
            <Route path="documents" element={<WorkspaceDocumentsPage />} />
            <Route path="review" element={<WorkspaceReviewPage />} />
            <Route path="approvals" element={<WorkspaceApprovalsPage />} />
            <Route path="repositories" element={<WorkspaceRepositoriesPage />} />
            <Route path="repositories/:repositoryId/analysis-jobs" element={<AnalysisJobsPage />} />
            <Route path="repositories/:repositoryId/drift-issues" element={<DriftIssuesPage />} />
          </Route>
        </Route>
      </Route>

      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}
