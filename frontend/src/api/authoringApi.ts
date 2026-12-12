import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { requestEnvelope } from "@/api/client/envelope";

export type DocumentState =
  | "DRAFT"
  | "IN_REVIEW"
  | "APPROVED"
  | "PUBLISHED"
  | "NEEDS_REVALIDATION"
  | "REJECTED"
  | "SUPERSEDED";

export type ReviewStage = "STAFF_REVIEW" | "MANAGER_APPROVAL";
export type ContentFormat = "MARKDOWN" | "TEXT";
export type DraftSourceTargetKind = "TRACKED_BRANCH" | "PR";
export type DraftSourceRelationship = "CODE_RELATED" | "INDEPENDENT";
export type DriftSeverity = "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";
export type ReviewAction = "PASS" | "RETURN_FOR_REVISION";
export type ReviewHistoryOrigin = "AUDIT" | "REVIEW_DECISION" | "CONTENT_REVISION";

export interface SourceBinding {
  repositoryConnectionId: string;
  targetKind: string | null;
  targetRef: string | null;
  headSha: string | null;
  comparisonSha: string | null;
  configRevision: string | null;
  capturedAt: string | null;
}

export interface DocumentVersionMutationView {
  documentId: string;
  versionId: string;
  state: DocumentState;
  reviewStage: ReviewStage | null;
  revision: number;
  sourceBinding: SourceBinding | null;
}

export interface EvidenceItem {
  ref: string;
  kind: string;
  sourceRef: string | null;
  artifactRef: string | null;
  attachedAt: string;
}

export interface EtagResource<T> {
  data: T;
  etag: string | null;
}

export interface CreateDocumentPayload {
  title: string;
  collectionId: string;
  repositoryConnectionId: string;
}

export interface DocumentCreatedResponse {
  documentId: string;
  workspaceId: string;
  collectionId: string;
  repositoryConnectionId: string;
  title: string;
  ownershipRef: string;
  status: string;
}

export interface DocumentDetailsView {
  documentId: string;
  workspaceId: string;
  collectionId: string;
  repositoryConnectionId: string | null;
  title: string;
  ownershipRef: string;
  status: string;
  createdAt: string;
  updatedAt: string;
  latestVersionId: string | null;
}

export interface DocumentVersionSummary {
  versionId: string;
  versionNo: number;
  state: DocumentState;
  reviewStage: ReviewStage | null;
  revision: number;
  creatorActorRef: string;
  createdAt: string;
}

export interface DocumentVersionPage {
  documentId: string;
  items: DocumentVersionSummary[];
  page: number;
  size: number;
  totalElements: number;
}

export interface DraftSourceLinkInput {
  sourcePath: string;
  symbol?: string | null;
}

export interface CreateDraftPayload {
  content: string;
  contentFormat?: ContentFormat;
  templateVersionId?: string | null;
  targetKind: DraftSourceTargetKind;
  targetRef: string;
  explicitSha?: string | null;
  sourceRelationship: DraftSourceRelationship;
  sourceLinks?: DraftSourceLinkInput[];
}

export interface DocumentSourceLinkView {
  id: string;
  documentId: string;
  documentVersionId: string;
  sourcePath: string;
  symbol: string | null;
  sectionRef: string | null;
}

export type SourceLinkCompleteness = "COMPLETE" | "UNMAPPED" | "INCOMPLETE";

export interface ReplaceDocumentSourceLinksPayload {
  documentVersionId: string;
  completeness: SourceLinkCompleteness;
  links: Array<{
    documentVersionId: string;
    sourcePath: string;
    symbol?: string | null;
    sectionRef?: string | null;
  }>;
}

export interface DocumentDraftCreatedResponse {
  versionId: string;
  documentId: string;
  versionNo: number;
  state: DocumentState;
  revision: number;
  sourceSha: string | null;
  createdAt: string;
}

export interface DocumentVersionDetailsView {
  versionId: string;
  documentId: string;
  versionNo: number;
  state: DocumentState;
  reviewStage: ReviewStage | null;
  revision: number;
  creatorActorRef: string;
  initiatedByIdentityId: string | null;
  createdAt: string;
  templateVersionId: string | null;
  sourceSha: string | null;
  sourceTargetKind: string | null;
  sourceTargetRef: string | null;
  sourceComparisonSha: string | null;
  sourceConfigRevision: string | null;
  sourceCapturedAt: string | null;
  content: string | null;
  contentFormat: ContentFormat | null;
  contentRef: string | null;
  contentRevisionNo: number | null;
  editorIdentityId: string | null;
  contentCreatedAt: string | null;
}

export interface DocumentEvidenceView {
  versionId: string;
  sourceBinding: SourceBinding | null;
  evidence: EvidenceItem[];
  page: number;
  size: number;
  totalElements: number;
}

export type RevalidationStage = "DRAFT" | "STAFF_REVIEW" | "MANAGER_APPROVAL" | "APPROVED";
export type RevalidationOutcome = "NO_RELEVANT_IMPACT" | "RELEVANT_IMPACT";
export type RevalidationCode = "DOCUMENT_REVALIDATED" | "DOCUMENT_REVALIDATION_BLOCKED" | string;

export interface RevalidationResultView {
  revalidationId: string;
  documentVersionId: string;
  priorStage: RevalidationStage;
  resultingState: DocumentState;
  resultingReviewStage: ReviewStage | null;
  outcome: RevalidationOutcome;
  evidenceStatus: string;
  evaluatedHeadSha: string;
  revision: number;
  checkedAt: string;
}

export interface RevalidationResponse {
  code: RevalidationCode;
  message: string;
  data: RevalidationResultView;
  etag: string | null;
}

function buildPageParams(page?: number, size?: number): Record<string, number> | undefined {
  const params: Record<string, number> = {};
  if (page !== undefined) {
    params.page = page;
  }
  if (size !== undefined) {
    params.size = size;
  }
  return Object.keys(params).length > 0 ? params : undefined;
}

/**
 * Creates a canonical ACTIVE document inside a workspace collection (API-100).
 */
export async function createDocument(
  workspaceId: string,
  payload: CreateDocumentPayload,
  idempotencyKey = createIdempotencyKey(),
): Promise<DocumentCreatedResponse> {
  const envelope = await requestEnvelope<DocumentCreatedResponse>({
    method: "POST",
    url: `/api/v1/workspaces/${workspaceId}/documents`,
    data: payload,
    idempotencyKey,
  });
  return envelope.data;
}

/**
 * Loads document metadata and latestVersionId (API-101).
 */
export async function getDocument(documentId: string): Promise<DocumentDetailsView> {
  const envelope = await requestEnvelope<DocumentDetailsView>({
    method: "GET",
    url: `/api/v1/documents/${documentId}`,
  });
  return envelope.data;
}

/**
 * Lists paginated version summaries for a document, newest first (API-104).
 */
export async function getDocumentVersions(
  documentId: string,
  page = 0,
  size = 20,
): Promise<DocumentVersionPage> {
  const envelope = await requestEnvelope<DocumentVersionPage>({
    method: "GET",
    url: `/api/v1/documents/${documentId}/versions`,
    params: buildPageParams(page, size),
  });
  return envelope.data;
}

/**
 * Creates a manual draft version anchored to a repository branch or PR (API-105).
 */
export async function createDraft(
  documentId: string,
  payload: CreateDraftPayload,
  idempotencyKey = createIdempotencyKey(),
): Promise<DocumentDraftCreatedResponse> {
  const body: Record<string, unknown> = {
    content: payload.content,
    contentFormat: payload.contentFormat ?? "MARKDOWN",
    templateVersionId: payload.templateVersionId ?? null,
    targetKind: payload.targetKind,
    targetRef: payload.targetRef,
    explicitSha: payload.explicitSha || null,
    sourceRelationship: payload.sourceRelationship,
  };
  if (payload.sourceLinks && payload.sourceLinks.length > 0) {
    body.sourceLinks = payload.sourceLinks;
  }
  const envelope = await requestEnvelope<DocumentDraftCreatedResponse>({
    method: "POST",
    url: `/api/v1/documents/${documentId}/versions`,
    data: body,
    idempotencyKey,
  });
  return envelope.data;
}

/**
 * Loads full document version details, content, and strong ETag (API-106).
 */
export async function getDocumentVersion(
  versionId: string,
): Promise<EtagResource<DocumentVersionDetailsView>> {
  const envelope = await requestEnvelope<DocumentVersionDetailsView>({
    method: "GET",
    url: `/api/v1/document-versions/${versionId}`,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}

/**
 * Replaces the full content of a DRAFT version using strong ETag optimistic locking (API-107).
 */
export async function patchDraftContent(
  versionId: string,
  content: string,
  ifMatch: string,
): Promise<EtagResource<DocumentVersionMutationView>> {
  const envelope = await requestEnvelope<DocumentVersionMutationView>({
    method: "PATCH",
    url: `/api/v1/document-versions/${versionId}/content`,
    data: { content },
    ifMatch,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}

/**
 * Lists persisted source/draft evidence for a document version (API-108).
 */
export async function getVersionEvidence(
  versionId: string,
  page = 0,
  size = 20,
): Promise<DocumentEvidenceView> {
  const envelope = await requestEnvelope<DocumentEvidenceView>({
    method: "GET",
    url: `/api/v1/document-versions/${versionId}/evidence`,
    params: buildPageParams(page, size),
  });
  return envelope.data;
}

/**
 * Submits a DRAFT version into Staff Review with If-Match and Idempotency-Key (API-113).
 */
export async function submitForReview(
  versionId: string,
  ifMatch: string,
  note?: string | null,
  idempotencyKey = createIdempotencyKey(),
): Promise<EtagResource<DocumentVersionMutationView>> {
  const trimmedNote = note?.trim();
  const envelope = await requestEnvelope<DocumentVersionMutationView>({
    method: "POST",
    url: `/api/v1/document-versions/${versionId}/submit`,
    data: { note: trimmedNote ? trimmedNote : null },
    ifMatch,
    idempotencyKey,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}

/**
 * Lists explicit source file links recorded on a document across versions (API-103).
 */
export async function getDocumentSourceLinks(
  documentId: string,
  signal?: AbortSignal,
): Promise<DocumentSourceLinkView[]> {
  const envelope = await requestEnvelope<DocumentSourceLinkView[]>({
    method: "GET",
    url: `/api/v1/documents/${documentId}/source-links`,
    signal,
  });
  return envelope.data;
}

/**
 * Replaces and verifies explicit source file links for an exact Draft version (API-170).
 */
export async function replaceDocumentSourceLinks(
  documentId: string,
  payload: ReplaceDocumentSourceLinksPayload,
): Promise<DocumentSourceLinkView[]> {
  const envelope = await requestEnvelope<DocumentSourceLinkView[]>({
    method: "PUT",
    url: `/api/v1/documents/${documentId}/source-links`,
    data: payload,
  });
  return envelope.data;
}

/**
 * Revalidates a NEEDS_REVALIDATION document version synchronously under If-Match ETag (API-114).
 */
export async function revalidateDocumentVersion(
  versionId: string,
  ifMatch: string,
): Promise<RevalidationResponse> {
  const envelope = await requestEnvelope<RevalidationResultView>({
    method: "POST",
    url: `/api/v1/document-versions/${versionId}/revalidations`,
    ifMatch,
  });
  return {
    code: envelope.code,
    message: envelope.message,
    data: envelope.data,
    etag: envelope.etag,
  };
}
