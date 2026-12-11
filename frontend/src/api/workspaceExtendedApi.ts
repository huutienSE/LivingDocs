import { requestEnvelope } from "@/api/client/envelope";

export interface WorkspaceCollectionView {
  collectionId: string;
  workspaceId: string;
  name: string;
  description?: string | null;
  documentCount?: number;
  updatedAt?: string;
}

export interface WorkspaceTemplateView {
  templateId: string;
  workspaceId: string;
  name: string;
  content?: string;
  category?: string;
  status?: string;
}

export interface KnowledgeSearchItem {
  documentId: string;
  title: string;
  collectionName?: string | null;
  excerpt?: string | null;
  freshnessStatus?: string | null;
}

export interface LinkedCodeEntityView {
  entityId: string;
  symbol: string;
  sourcePath?: string;
  documentId?: string;
  documentTitle?: string;
  driftStatus?: string;
}

export interface RepositoryPullRequestView {
  prNumber: number;
  title: string;
  author?: string | null;
  status: string;
  updatedAt?: string | null;
}

export interface RepositoryCommitView {
  commitSha: string;
  message: string;
  author?: string | null;
  committedAt?: string | null;
}

export interface DriftPolicyView {
  minimumSeverity: "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";
  ignoredPaths: string[];
  autoGenerateSuggestions?: boolean;
}

export interface CodeEntityView {
  entityId: string;
  symbol: string;
  kind: string;
  sourcePath: string;
  linkedDocumentCount?: number;
}

export interface CodeDependencyView {
  focusSymbol: string;
  upstreamCallers: string[];
  downstreamDependencies: string[];
}

export async function listWorkspaceCollections(
  workspaceId: string,
  signal?: AbortSignal,
): Promise<WorkspaceCollectionView[]> {
  const envelope = await requestEnvelope<{ items?: WorkspaceCollectionView[] } | WorkspaceCollectionView[]>({
    method: "GET",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/collections`,
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function createWorkspaceCollection(
  workspaceId: string,
  payload: { name: string; description?: string },
): Promise<WorkspaceCollectionView> {
  const envelope = await requestEnvelope<WorkspaceCollectionView>({
    method: "POST",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/collections`,
    data: payload,
  });
  return envelope.data;
}

export async function listWorkspaceTemplates(
  workspaceId: string,
  signal?: AbortSignal,
): Promise<WorkspaceTemplateView[]> {
  const envelope = await requestEnvelope<{ items?: WorkspaceTemplateView[] } | WorkspaceTemplateView[]>({
    method: "GET",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/templates`,
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function createWorkspaceTemplate(
  workspaceId: string,
  payload: { name: string; content: string },
): Promise<WorkspaceTemplateView> {
  const envelope = await requestEnvelope<WorkspaceTemplateView>({
    method: "POST",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/templates`,
    data: payload,
  });
  return envelope.data;
}

export async function searchWorkspaceKnowledge(
  workspaceId: string,
  query: string,
  signal?: AbortSignal,
): Promise<KnowledgeSearchItem[]> {
  const envelope = await requestEnvelope<{ items?: KnowledgeSearchItem[] } | KnowledgeSearchItem[]>({
    method: "POST",
    url: "/api/v1/knowledge/search",
    data: { workspaceId, query },
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function listLinkedCodeEntities(
  workspaceId: string,
  signal?: AbortSignal,
): Promise<LinkedCodeEntityView[]> {
  const envelope = await requestEnvelope<{ items?: LinkedCodeEntityView[] } | LinkedCodeEntityView[]>({
    method: "GET",
    url: "/api/v1/knowledge/linked-code-entities",
    params: { workspaceId },
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function getTrackedBranches(
  repositoryId: string,
  signal?: AbortSignal,
): Promise<string[]> {
  const envelope = await requestEnvelope<{ branches?: string[] } | string[]>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/tracked-branches`,
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.branches ?? []);
}

export async function updateTrackedBranches(
  repositoryId: string,
  branches: string[],
): Promise<string[]> {
  const envelope = await requestEnvelope<{ branches?: string[] } | string[]>({
    method: "PUT",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/tracked-branches`,
    data: { branches },
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.branches ?? []);
}

export async function listRepositoryPullRequests(
  repositoryId: string,
  signal?: AbortSignal,
): Promise<RepositoryPullRequestView[]> {
  const envelope = await requestEnvelope<{ items?: RepositoryPullRequestView[] } | RepositoryPullRequestView[]>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/pull-requests`,
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function listRepositoryCommits(
  repositoryId: string,
  signal?: AbortSignal,
): Promise<RepositoryCommitView[]> {
  const envelope = await requestEnvelope<{ items?: RepositoryCommitView[] } | RepositoryCommitView[]>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/commits`,
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function requestRepositoryResync(repositoryId: string): Promise<void> {
  await requestEnvelope<unknown>({
    method: "POST",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/resyncs`,
  });
}

export async function triggerAnalysisJob(payload: {
  repositoryId: string;
  targetKind: string;
  targetRef: string;
}): Promise<unknown> {
  const envelope = await requestEnvelope<unknown>({
    method: "POST",
    url: "/api/v1/analysis-jobs",
    data: payload,
  });
  return envelope.data;
}

export async function replayAnalysisJob(jobId: string): Promise<unknown> {
  const envelope = await requestEnvelope<unknown>({
    method: "POST",
    url: `/api/v1/analysis-jobs/${encodeURIComponent(jobId)}/replay`,
  });
  return envelope.data;
}

export async function getDriftPolicy(
  repositoryId: string,
  signal?: AbortSignal,
): Promise<DriftPolicyView> {
  const envelope = await requestEnvelope<DriftPolicyView>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/drift-policy`,
    signal,
  });
  return envelope.data;
}

export async function updateDriftPolicy(
  repositoryId: string,
  policy: DriftPolicyView,
): Promise<DriftPolicyView> {
  const envelope = await requestEnvelope<DriftPolicyView>({
    method: "PUT",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/drift-policy`,
    data: policy,
  });
  return envelope.data;
}

export async function listCodeEntities(
  repositoryId: string,
  signal?: AbortSignal,
): Promise<CodeEntityView[]> {
  const envelope = await requestEnvelope<{ items?: CodeEntityView[] } | CodeEntityView[]>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/code-entities`,
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function getCodeDependencies(
  repositoryId: string,
  signal?: AbortSignal,
): Promise<CodeDependencyView[]> {
  const envelope = await requestEnvelope<{ items?: CodeDependencyView[] } | CodeDependencyView[]>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/dependencies`,
    signal,
  });
  return Array.isArray(envelope.data) ? envelope.data : (envelope.data?.items ?? []);
}

export async function dismissDriftIssue(driftIssueId: string, reason: string): Promise<void> {
  await requestEnvelope<unknown>({
    method: "POST",
    url: `/api/v1/drift-issues/${encodeURIComponent(driftIssueId)}/dismiss`,
    data: { reason },
  });
}
