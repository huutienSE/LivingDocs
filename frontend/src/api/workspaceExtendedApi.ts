import { requestEnvelope } from "@/api/client/envelope";

export interface WorkspaceCollectionView {
  collectionId: string;
  workspaceId: string;
  name: string;
  description?: string | null;
  documentCount?: number;
  updatedAt?: string;
}

interface TemplateMetadata {
  templateId: string;
  scopeType: "TENANT" | "WORKSPACE";
  scopeRef: string;
  name: string;
  documentType: string;
  status: string;
  createdAt: string;
  updatedAt: string;
}

export interface WorkspaceTemplateSummary extends TemplateMetadata {
  latestVersionId: string;
  latestVersionNo: number;
}

export interface TemplateSection {
  key: string;
  title: string;
  required: boolean;
  order: number;
  description?: string | null;
}

export interface WorkspaceTemplateCreate {
  name: string;
  documentType: string;
  sections: TemplateSection[];
}

export interface WorkspaceTemplateView extends TemplateMetadata {
  versionId: string;
  versionNo: number;
  structureRef: string;
  sections: TemplateSection[];
  placeholders: { name: string; codeEntityType: string; bindingPath: string; required: boolean }[];
  formattingRules: Record<string, unknown>;
  publishedAt?: string | null;
}

export interface TrackedBranchConfiguration {
  repositoryConnectionId: string;
  defaultBranch: string | null;
  trackedBranches: string[];
  configRevision: string;
}

export interface TrackedBranchUpdate {
  trackedBranches: string[];
  expectedConfigRevision: string;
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
): Promise<WorkspaceTemplateSummary[]> {
  const envelope = await requestEnvelope<{ items: WorkspaceTemplateSummary[] }>({
    method: "GET",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/templates`,
    signal,
  });
  return envelope.data.items;
}

export async function createWorkspaceTemplate(
  workspaceId: string,
  payload: WorkspaceTemplateCreate,
): Promise<WorkspaceTemplateView> {
  const envelope = await requestEnvelope<WorkspaceTemplateView>({
    method: "POST",
    url: `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/templates`,
    data: payload,
  });
  return envelope.data;
}

export async function getTrackedBranches(
  repositoryId: string,
  signal?: AbortSignal,
): Promise<TrackedBranchConfiguration> {
  const envelope = await requestEnvelope<TrackedBranchConfiguration>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/tracked-branches`,
    signal,
  });
  return envelope.data;
}

export async function updateTrackedBranches(
  repositoryId: string,
  payload: TrackedBranchUpdate,
): Promise<TrackedBranchConfiguration> {
  const envelope = await requestEnvelope<TrackedBranchConfiguration>({
    method: "PUT",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/tracked-branches`,
    data: payload,
  });
  return envelope.data;
}
