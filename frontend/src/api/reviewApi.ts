import type {
  ContentFormat,
  DocumentState,
  DocumentVersionMutationView,
  DriftSeverity,
  EtagResource,
  EvidenceItem,
  ReviewAction,
  ReviewHistoryOrigin,
  ReviewStage,
} from "@/api/authoringApi";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { requestEnvelope } from "@/api/client/envelope";

export interface ReviewQueueQueryParams {
  page?: number;
  size?: number;
  workspaceId?: string;
  repositoryConnectionId?: string;
  templateId?: string;
  driftSeverity?: DriftSeverity;
  sort?: string;
  direction?: "ASC" | "DESC";
}

export interface ReviewQueueItem {
  versionId: string;
  documentId: string;
  documentTitle: string;
  versionNo: number;
  state: string;
  reviewStage: string;
  workspaceId: string;
  repositoryConnectionId: string | null;
  templateId: string | null;
  templateVersionId: string | null;
  sourceSha: string | null;
  driftSeverity: DriftSeverity | null;
  submittedAt: string | null;
  submittedBy: string | null;
}

export interface ReviewQueueView {
  items: ReviewQueueItem[];
  page: number;
  size: number;
  totalElements: number;
}

export interface ReviewContextTemplate {
  templateId: string;
  templateVersionId: string;
  name: string;
  documentType: string;
  versionNo: number;
  structureRef: string;
  formattingRules: Record<string, unknown>;
  publishedAt: string | null;
}

export interface ReviewContextBaseline {
  versionId: string;
  versionNo: number;
  state: DocumentState;
  sourceSha: string | null;
  content: string | null;
  contentFormat: ContentFormat | null;
  contentRef: string | null;
  contentRevisionNo: number | null;
}

export interface ReviewContextView {
  version: DocumentVersionMutationView;
  documentTitle: string;
  versionNo: number;
  content: string | null;
  contentFormat: ContentFormat | null;
  contentRef: string | null;
  contentRevisionNo: number | null;
  submittedBy: string | null;
  submittedAt: string | null;
  reviewRound: number;
  template: ReviewContextTemplate | null;
  baseline: ReviewContextBaseline | null;
  evidence: EvidenceItem[];
}

export interface ReviewCommentView {
  id: string;
  versionId: string;
  actorIdentityId: string;
  sectionRef: string | null;
  message: string;
  createdAt: string;
}

export interface ReviewCommentList {
  versionId: string;
  items: ReviewCommentView[];
  page: number;
  size: number;
  totalElements: number;
}

export interface StaffTextCorrection {
  startOffset: number;
  endOffset: number;
  expectedText: string;
  replacementText: string;
}

export interface StaffMinorEditPayload {
  baseContentRevisionNo: number;
  corrections: StaffTextCorrection[];
  reason: string;
}

export interface StaffDecisionPayload {
  decision: ReviewAction;
  feedback?: string | null;
  evidenceRefs?: string[];
}

export interface ReviewHistoryItem {
  id: string;
  origin: ReviewHistoryOrigin;
  actorRef: string;
  action: string;
  occurredAt: string;
  decision: ReviewAction | null;
  decisionId: string | null;
  feedback: string | null;
  note: string | null;
  reviewRound: number | null;
  previousState: DocumentState | null;
  newState: DocumentState | null;
  previousReviewStage: ReviewStage | null;
  newReviewStage: ReviewStage | null;
  previousRevision: number | null;
  newRevision: number | null;
  contentRevisionNo: number | null;
}

export interface ReviewHistoryView {
  versionId: string;
  documentId: string;
  state: DocumentState;
  reviewStage: ReviewStage | null;
  revision: number;
  items: ReviewHistoryItem[];
  page: number;
  size: number;
  totalElements: number;
}

function cleanQueryParams(params: ReviewQueueQueryParams): Record<string, string | number> {
  const result: Record<string, string | number> = {};
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && String(value).trim().length > 0) {
      result[key] = value;
    }
  }
  return result;
}

/**
 * Lists Staff Review queue items within the caller's granted scope (API-115).
 */
export async function listReviewQueue(
  params: ReviewQueueQueryParams = {},
): Promise<ReviewQueueView> {
  const envelope = await requestEnvelope<ReviewQueueView>({
    method: "GET",
    url: "/api/v1/review-queue",
    params: cleanQueryParams(params),
  });
  return envelope.data;
}

/**
 * Loads full canonical review context and strong ETag for a document version (API-116).
 */
export async function getReviewContext(
  versionId: string,
): Promise<EtagResource<ReviewContextView>> {
  const envelope = await requestEnvelope<ReviewContextView>({
    method: "GET",
    url: `/api/v1/document-versions/${versionId}/review-context`,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}

/**
 * Lists chronological review comments for a document version (API-117).
 */
export async function listReviewComments(
  versionId: string,
  page = 0,
  size = 20,
): Promise<ReviewCommentList> {
  const envelope = await requestEnvelope<ReviewCommentList>({
    method: "GET",
    url: `/api/v1/document-versions/${versionId}/review-comments`,
    params: { page, size },
  });
  return envelope.data;
}

/**
 * Adds a staff feedback comment without changing workflow state (API-118).
 */
export async function createReviewComment(
  versionId: string,
  payload: { sectionRef?: string | null; message: string },
): Promise<ReviewCommentView> {
  const trimmedSection = payload.sectionRef?.trim();
  const envelope = await requestEnvelope<ReviewCommentView>({
    method: "POST",
    url: `/api/v1/document-versions/${versionId}/review-comments`,
    data: {
      sectionRef: trimmedSection ? trimmedSection : null,
      message: payload.message,
    },
  });
  return envelope.data;
}

/**
 * Applies targeted prose-only corrections during Staff Review with If-Match (API-119).
 */
export async function applyStaffMinorEdit(
  versionId: string,
  payload: StaffMinorEditPayload,
  ifMatch: string,
): Promise<EtagResource<DocumentVersionMutationView>> {
  const envelope = await requestEnvelope<DocumentVersionMutationView>({
    method: "PATCH",
    url: `/api/v1/document-versions/${versionId}/staff-edits`,
    data: payload,
    ifMatch,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}

/**
 * Records a Staff Review PASS or RETURN_FOR_REVISION decision with If-Match and Idempotency-Key (API-120).
 */
export async function recordStaffDecision(
  versionId: string,
  payload: StaffDecisionPayload,
  ifMatch: string,
  idempotencyKey = createIdempotencyKey(),
): Promise<EtagResource<DocumentVersionMutationView>> {
  const trimmedFeedback = payload.feedback?.trim();
  const envelope = await requestEnvelope<DocumentVersionMutationView>({
    method: "POST",
    url: `/api/v1/document-versions/${versionId}/staff-decisions`,
    data: {
      decision: payload.decision,
      feedback: trimmedFeedback ? trimmedFeedback : null,
      evidenceRefs: payload.evidenceRefs ?? [],
    },
    ifMatch,
    idempotencyKey,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}

/**
 * Lists chronological review history and audit events for a document version (API-121).
 */
export async function listReviewHistory(
  versionId: string,
  page = 0,
  size = 20,
): Promise<ReviewHistoryView> {
  const envelope = await requestEnvelope<ReviewHistoryView>({
    method: "GET",
    url: `/api/v1/document-versions/${versionId}/review-history`,
    params: { page, size },
  });
  return envelope.data;
}
