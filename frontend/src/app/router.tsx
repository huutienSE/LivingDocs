import { Navigate, Route, Routes } from "react-router-dom";
import {
  PublicOnlyRoute,
  PlatformIndex,
  RequireAuthRoute,
  RequirePlatformAdminRoute,
  RequirePlatformPage,
  RequireTenantOwnerRoute,
  RequireWorkspaceAccessRoute,
} from "@/auth/guards";
import { platformPages } from "@/auth/platformAccess";
import { AccountAccessPage } from "@/features/account/AccountAccessPage";
import { AccountOverviewPage } from "@/features/account/AccountOverviewPage";
import { AccountRequestsPage } from "@/features/account/AccountRequestsPage";
import { AccountSecurityPage } from "@/features/account/AccountSecurityPage";
import { AdminOverviewPage } from "@/features/admin/AdminOverviewPage";
import { AdminGrantsPage } from "@/features/admin/grants/AdminGrantsPage";
import { AdminMembersPage } from "@/features/admin/members/AdminMembersPage";
import { AdminSettingsPage } from "@/features/admin/settings/AdminSettingsPage";
import { AdminWorkspaceDetailPage } from "@/features/admin/workspaces/AdminWorkspaceDetailPage";
import { AdminWorkspacesPage } from "@/features/admin/workspaces/AdminWorkspacesPage";
import { OAuthCompletePage } from "@/features/auth/OAuthCompletePage";
import { LoginPage } from "@/features/auth/LoginPage";
import { RegisterPage } from "@/features/auth/RegisterPage";
import { LandingPage } from "@/features/landing/LandingPage";
import { OnboardingPage } from "@/features/onboarding/OnboardingPage";
import { WorkspaceApprovalsPage } from "@/features/workspace/approvals/WorkspaceApprovalsPage";
import { WorkspaceDocumentsPage } from "@/features/workspace/documents/WorkspaceDocumentsPage";
import { AnalysisJobsPage } from "@/features/workspace/intelligence/AnalysisJobsPage";
import { DriftIssuesPage } from "@/features/workspace/intelligence/DriftIssuesPage";
import { WorkspaceAnalysisHubPage } from "@/features/workspace/intelligence/WorkspaceAnalysisHubPage";
import { WorkspaceDriftHubPage } from "@/features/workspace/intelligence/WorkspaceDriftHubPage";
import { WorkspaceKnowledgePage } from "@/features/workspace/knowledge/WorkspaceKnowledgePage";
import { GitHubAuthCompletePage } from "@/features/workspace/repositories/GitHubAuthCompletePage";
import { WorkspaceRepositoriesPage } from "@/features/workspace/repositories/WorkspaceRepositoriesPage";
import { WorkspaceReviewPage } from "@/features/workspace/review/WorkspaceReviewPage";
import { WorkspaceOverviewPage } from "@/features/workspace/WorkspaceOverviewPage";
import { AccountShell } from "@/layouts/AccountShell";
import { OnboardingShell } from "@/layouts/OnboardingShell";
import { PlatformAdminShell } from "@/layouts/PlatformAdminShell";
import { PlatformProvisioningRequestsPage } from "@/features/platform/PlatformProvisioningRequestsPage";
import { PlatformOverviewPage } from "@/features/platform/administration/PlatformOverviewPage";
import { PlatformOrganizationsPage } from "@/features/platform/administration/PlatformOrganizationsPage";
import { PlatformAccountsPage } from "@/features/platform/administration/PlatformAccountsPage";
import { PlatformAuditPage } from "@/features/platform/administration/PlatformAuditPage";
import {
  PlatformConfigurationPage,
  PlatformOperationsHealthPage,
  PlatformOperationsJobsPage,
} from "@/features/platform/administration/PlatformPlannedPages";
import { TenantOwnerShell } from "@/layouts/TenantOwnerShell";
import { WorkspaceShell } from "@/layouts/WorkspaceShell";

/**
 * Application route tree enforcing separation between Landing, Auth, and post-login 3-Shell routes.
 */
export function AppRoutes() {
  return (
    <Routes>
      <Route path="/auth/oauth/complete" element={<OAuthCompletePage />} />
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

        <Route path="/account" element={<AccountShell />}>
          <Route index element={<AccountOverviewPage />} />
          <Route path="access" element={<AccountAccessPage />} />
          <Route path="security" element={<AccountSecurityPage />} />
          <Route path="requests" element={<AccountRequestsPage />} />
        </Route>

        <Route element={<RequirePlatformAdminRoute />}>
          <Route path="/platform" element={<PlatformAdminShell />}>
            <Route index element={<PlatformIndex />} />
            <Route element={<RequirePlatformPage page="queue" />}>
              <Route path={platformPages.queue.path} element={<PlatformProvisioningRequestsPage />} />
            </Route>
            <Route element={<RequirePlatformPage page="overview" />}>
              <Route path={platformPages.overview.path} element={<PlatformOverviewPage />} />
            </Route>
            <Route element={<RequirePlatformPage page="organizations" />}>
              <Route path={`${platformPages.organizations.path}/:tenantId?`} element={<PlatformOrganizationsPage />} />
            </Route>
            <Route element={<RequirePlatformPage page="accounts" />}>
              <Route path={`${platformPages.accounts.path}/:identityId?`} element={<PlatformAccountsPage key="accounts" />} />
            </Route>
            <Route element={<RequirePlatformPage page="administrators" />}>
              <Route path={`${platformPages.administrators.path}/:identityId?`} element={<PlatformAccountsPage key="administrators" adminAccess />} />
            </Route>
            <Route element={<RequirePlatformPage page="audit" />}>
              <Route path={platformPages.audit.path} element={<PlatformAuditPage />} />
            </Route>
            <Route path="configuration/:section" element={<PlatformConfigurationPage />} />
            <Route path="operations/jobs" element={<PlatformOperationsJobsPage />} />
            <Route path="operations/health" element={<PlatformOperationsHealthPage />} />
          </Route>
        </Route>

        <Route element={<RequireTenantOwnerRoute />}>
          <Route path="/admin" element={<TenantOwnerShell />}>
            <Route index element={<AdminOverviewPage />} />
            <Route path="grants" element={<AdminGrantsPage />} />
            <Route path="workspaces" element={<AdminWorkspacesPage />} />
            <Route path="workspaces/:workspaceId" element={<AdminWorkspaceDetailPage />} />
            <Route path="members" element={<AdminMembersPage />} />
            <Route path="settings" element={<AdminSettingsPage />} />
          </Route>
        </Route>

        <Route element={<RequireWorkspaceAccessRoute />}>
          <Route path="/workspaces/:workspaceId" element={<WorkspaceShell />}>
            <Route index element={<WorkspaceOverviewPage />} />
            <Route path="documents" element={<WorkspaceDocumentsPage />} />
            <Route path="knowledge" element={<WorkspaceKnowledgePage />} />
            <Route path="review" element={<WorkspaceReviewPage />} />
            <Route path="approvals" element={<WorkspaceApprovalsPage />} />
            <Route path="repositories" element={<WorkspaceRepositoriesPage />} />
            <Route path="analysis-jobs" element={<WorkspaceAnalysisHubPage />} />
            <Route path="drift-issues" element={<WorkspaceDriftHubPage />} />
            <Route path="repositories/:repositoryId/analysis-jobs" element={<AnalysisJobsPage />} />
            <Route path="repositories/:repositoryId/drift-issues" element={<DriftIssuesPage />} />
          </Route>
        </Route>
      </Route>

      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}
