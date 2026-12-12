import type {
  DocumentState,
  DocumentVersionMutationView,
  EtagResource,
  ReviewAction,
  ReviewStage,
  SourceBinding,
} from "@/api/authoringApi";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { requestEnvelope } from "@/api/client/envelope";

export type ManagerDecisionAction =
  | "FINAL_APPROVE"
  | "RETURN_TO_STAFF"
  | "RETURN_TO_DEVELOPER"
  | "REJECT";

export interface ApprovalQueueItem {
  documentId: string;
  versionId: string;
  documentTitle: string;
  versionNo: number;
  workspaceId: string;
  repositoryConnectionId: string | null;
  sourceSha: string | null;
  revision: number;
  state: DocumentState;
  reviewStage: ReviewStage;
  staffPassedAt: string | null;
}

export interface ApprovalQueueView {
  items: ApprovalQueueItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface ApprovalContentMeta {
  revisionNo: number;
  contentRef: string;
  editorIdentityId: string;
  createdAt: string;
}

export interface ApprovalStaffDecisionItem {
  decisionId: string;
  roundNo: number;
  decision: ReviewAction;
  reviewerIdentityId: string;
  reason: string | null;
  decidedAt: string;
}

export interface ApprovalManagerDecisionItem {
  decisionId: string;
  roundNo: number;
  decision: ManagerDecisionAction;
  approverIdentityId: string;
  reason: string | null;
  decidedAt: string;
}

export interface ApprovalEvidenceItem {
  evidenceId: string;
  evidenceType: string;
  sourceRef: string | null;
  artifactRef: string | null;
  attachedAt: string;
}

export interface ApprovalContextView {
  version: DocumentVersionMutationView;
  documentTitle: string;
  versionNo: number;
  workspaceId: string;
  awaitingManagerDecision: boolean;
  currentContent: ApprovalContentMeta | null;
  staffDecisions: ApprovalStaffDecisionItem[];
  approvalDecisions: ApprovalManagerDecisionItem[];
  evidence: ApprovalEvidenceItem[];
}

export interface ManagerDecisionPayload {
  decision: ManagerDecisionAction;
  reason?: string | null;
  evidenceRefs?: string[];
}

export interface ApprovalHistoryItem {
  approvalDecisionId: string;
  roundNo: number;
  approverIdentityId: string;
  decision: ManagerDecisionAction;
  reason: string | null;
  decidedAt: string;
  resultingState: DocumentState | null;
  resultingStage: ReviewStage | null;
  resultingRevision: number | null;
  evidenceRefs: string[];
}

export interface ApprovalHistoryView {
  documentId: string;
  versionId: string;
  currentState: DocumentState;
  currentReviewStage: ReviewStage | null;
  currentRevision: number;
  items: ApprovalHistoryItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/**
 * Lists versions waiting for Manager approval inside the caller's approved grants (API-122).
 */
export async function listApprovalQueue(page = 0, size = 20): Promise<ApprovalQueueView> {
  const envelope = await requestEnvelope<ApprovalQueueView>({
    method: "GET",
    url: "/api/v1/approval-queue",
    params: { page, size },
  });
  return envelope.data;
}

/**
 * Loads approval context, decision history, evidence, and strong ETag (API-123).
 */
export async function getApprovalContext(
  versionId: string,
): Promise<EtagResource<ApprovalContextView>> {
  const envelope = await requestEnvelope<ApprovalContextView>({
    method: "GET",
    url: `/api/v1/document-versions/${versionId}/approval-context`,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}

/**
 * Records a Manager final decision with If-Match and Idempotency-Key (API-124).
 */
export async function recordManagerDecision(
  versionId: string,
  payload: ManagerDecisionPayload,
  ifMatch: string,
  idempotencyKey = createIdempotencyKey(),
): Promise<EtagResource<DocumentVersionMutationView>> {
  const trimmedReason = payload.reason?.trim();
  const envelope = await requestEnvelope<DocumentVersionMutationView>({
    method: "POST",
    url: `/api/v1/document-versions/${versionId}/manager-decisions`,
    data: {
      decision: payload.decision,
      reason: trimmedReason ? trimmedReason : null,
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

export interface PublishedDocumentVersionView {
  documentId: string;
  versionId: string;
  state: "PUBLISHED";
  reviewStage: ReviewStage | null;
  revision: number;
  sourceBinding: SourceBinding | null;
  publishedAt: string;
}

/**
 * Lists chronological Manager approval history for a document version (API-125).
 */
export async function listApprovalHistory(
  versionId: string,
  page = 0,
  size = 20,
): Promise<ApprovalHistoryView> {
  const envelope = await requestEnvelope<ApprovalHistoryView>({
    method: "GET",
    url: `/api/v1/document-versions/${versionId}/approval-history`,
    params: { page, size },
  });
  return envelope.data;
}

/**
 * Publishes an approved document version using an explicit empty body, If-Match, and Idempotency-Key (API-127).
 */
export async function publishDocumentVersion(
  versionId: string,
  ifMatch: string,
  idempotencyKey = createIdempotencyKey(),
): Promise<EtagResource<PublishedDocumentVersionView>> {
  const envelope = await requestEnvelope<PublishedDocumentVersionView>({
    method: "POST",
    url: `/api/v1/document-versions/${versionId}/publish`,
    data: {},
    ifMatch,
    idempotencyKey,
  });
  return {
    data: envelope.data,
    etag: envelope.etag,
  };
}
