import { requestEnvelope } from "@/api/client/envelope";

// Types mirror contracts/openapi/s03-intelligence.yaml (API-078/079/081, IMPLEMENTED).

export type AnalysisTargetKind = "PULL_REQUEST" | "TRACKED_BRANCH";
export type AnalysisJobStatus = "QUEUED" | "CLAIMED" | "COMPLETED" | "SUPPRESSED" | "FAILED" | "RETRY_PENDING";
export type AnalysisOutcome = "ACTIONABLE" | "RESOLVED" | "NO_IMPACT" | "INCONCLUSIVE";
export type AnalysisEvidenceStatus = "VERIFIED" | "PARTIAL" | "REJECTED";
export type AnalysisResultDisposition =
  | "PENDING"
  | "APPLIED_CURRENT"
  | "SUPPRESSED_STALE"
  | "DEFERRED_UNKNOWN_CURRENTNESS"
  | "TERMINAL_FAILED";
export type AnalysisProcessingStatus = "COMPLETE" | "PARTIAL" | "FAILED" | "OUT_OF_SCOPE";
export type FindingSeverityStatus = "EVALUATED" | "SEVERITY_NOT_EVALUATED";
export type FindingSeverity = "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";
export type FindingClassification = "REFERENTIAL" | "SIGNATURE" | "SEMANTIC";

export interface SourceBinding {
  repositoryConnectionId: string;
  targetKind: AnalysisTargetKind;
  targetRef: string;
  targetSha: string;
  comparisonBeforeSha: string | null;
}

export interface ControlledDraftProgress {
  state: "PREPARING" | "INDEXING" | "EXECUTING" | "MATERIALIZING" | "PREVIEW" |
    "DRAFT_CREATED" | "INCONCLUSIVE" | "BLOCKED" | "STALE" | "TIMED_OUT";
  reason: string | null;
  executionId: string;
  draftVersionId: string | null;
  confidenceBand: "HIGH" | "MEDIUM" | "LOW" | "NOT_EVALUATED" | null;
  needsAttention: boolean;
  verdict: "BEHAVIOR_MISMATCH" | "BEHAVIOR_CONSISTENT" | "INCONCLUSIVE" | null;
  previewPatch?: {
    sectionPath: string[];
    replacementMarkdown: string;
    claims: {
      evidenceId: string;
      sourcePath: string;
      documentQuote: string;
      oldValue: string;
      observedValue: string;
    }[];
  } | null;
}

export const IN_FLIGHT_AI_WORKFLOW_STATES: readonly ControlledDraftProgress["state"][] =
  ["PREPARING", "INDEXING", "EXECUTING", "MATERIALIZING"];

export interface AnalysisJobView {
  jobId: string;
  repositoryId: string;
  workspaceId: string;
  sourceBinding: SourceBinding;
  comparisonIntent: "REVISION_COMPARISON" | "INITIAL_ASSESSMENT";
  status: AnalysisJobStatus;
  aiWorkflow?: ControlledDraftProgress | null;
  resultDisposition: AnalysisResultDisposition;
  processingStatus: AnalysisProcessingStatus | null;
  overallOutcome: AnalysisOutcome | null;
  evidenceStatus: AnalysisEvidenceStatus | null;
  coverageSummary: Record<string, unknown>;
  safeDiagnostics: Record<string, unknown>[];
  createdAt: string;
  updatedAt: string;
}

export interface AnalysisJobPage {
  items: AnalysisJobView[];
  page: number;
  size: number;
  totalElements: number;
}

export interface EvidenceLocation {
  sourcePath: string;
  symbol?: string | null;
  startLine?: number | null;
  endLine?: number | null;
}

export interface AnalysisFindingView {
  findingId: string;
  driftIssueId: string | null;
  unitDisposition: "EVALUATED" | "EXCLUDED";
  impactOutcome: AnalysisOutcome;
  driftClassification: FindingClassification | null;
  severityStatus: FindingSeverityStatus;
  severity: FindingSeverity | null;
  issueAdmission: "SUPPORTED_BY_INITIAL_EVIDENCE" | "INSUFFICIENT_EVIDENCE" | "NOT_APPLICABLE";
  primaryReason: string;
  evidenceStatus: AnalysisEvidenceStatus;
  location?: EvidenceLocation;
}

export interface AnalysisJobEvidence {
  aiWorkflow?: ControlledDraftProgress | null;
  jobId: string;
  overallOutcome: AnalysisOutcome | null;
  evidenceStatus: AnalysisEvidenceStatus | null;
  items: AnalysisFindingView[];
}

export interface AnalysisJobListParams {
  page?: number;
  size?: number;
  status?: AnalysisJobStatus;
}

/** Job statuses that may still change; the UI keeps polling while a job is in one of them. */
export const IN_FLIGHT_JOB_STATUSES: readonly AnalysisJobStatus[] = ["QUEUED", "CLAIMED", "RETRY_PENDING"];

/** Loads one analysis job (API-078). */
export async function getAnalysisJob(jobId: string): Promise<AnalysisJobView> {
  const envelope = await requestEnvelope<AnalysisJobView>({
    method: "GET",
    url: `/api/v1/analysis-jobs/${encodeURIComponent(jobId)}`,
  });
  return envelope.data;
}

/** Lists analysis jobs of a repository, newest first (API-079). */
export async function listAnalysisJobs(
  repositoryId: string,
  params: AnalysisJobListParams = {},
): Promise<AnalysisJobPage> {
  const query: Record<string, string | number> = {};
  if (params.page !== undefined) query.page = params.page;
  if (params.size !== undefined) query.size = params.size;
  if (params.status) query.status = params.status;
  const envelope = await requestEnvelope<AnalysisJobPage>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/analysis-jobs`,
    params: query,
  });
  return envelope.data;
}

/** Loads per-finding evidence of an analysis job, including NO_IMPACT results (API-081). */
export async function getAnalysisJobEvidence(jobId: string): Promise<AnalysisJobEvidence> {
  const envelope = await requestEnvelope<AnalysisJobEvidence>({
    method: "GET",
    url: `/api/v1/analysis-jobs/${encodeURIComponent(jobId)}/evidence`,
  });
  return envelope.data;
}

// ---- Drift issues (API-082/083/085, IMPLEMENTED, LIV-128 / LIV-131) ----

export type DriftIssueState = "DETECTED" | "ANALYZED" | "SUGGESTED" | "RESOLVED" | "DISMISSED";
export type DriftObservationKind =
  | "MISMATCH_DETECTED"
  | "MISMATCH_ANALYZED"
  | "CONSISTENCY_REVERTED"
  | "DOCUMENT_PUBLISHED_RESOLVED";

export interface DriftIssueView {
  driftIssueId: string;
  repositoryId: string;
  workspaceId: string;
  targetKind: AnalysisTargetKind;
  targetRef: string;
  documentId: string;
  documentVersion: string;
  driftClassification: FindingClassification | null;
  severityStatus: FindingSeverityStatus;
  severity: FindingSeverity | null;
  state: DriftIssueState;
  openedAtSha: string;
  lastObservedSha: string;
  lastConsistentSha: string | null;
  lastObservedAt: string;
  revertObserved: boolean;
}

export interface DriftIssuePage {
  items: DriftIssueView[];
  page: number;
  size: number;
  totalElements: number;
}

export interface DriftEvidenceView {
  findingId: string;
  observationKind: DriftObservationKind;
  evaluatedTargetSha: string;
  documentVersion: string;
  documentBoundSha: string;
  observedAt: string;
  impactOutcome: AnalysisOutcome;
  evidenceStatus: AnalysisEvidenceStatus;
  primaryReason: string;
  location?: EvidenceLocation;
}

export interface DriftEvidenceList {
  driftIssueId: string;
  items: DriftEvidenceView[];
}

export interface DriftIssueListParams {
  page?: number;
  size?: number;
  state?: DriftIssueState;
  severity?: FindingSeverity;
  targetKind?: AnalysisTargetKind;
}

/** Lists drift issues of a repository, newest observation first (API-082). */
export async function listDriftIssues(
  repositoryId: string,
  params: DriftIssueListParams = {},
): Promise<DriftIssuePage> {
  const query: Record<string, string | number> = {};
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && String(value).length > 0) {
      query[key] = value as string | number;
    }
  }
  const envelope = await requestEnvelope<DriftIssuePage>({
    method: "GET",
    url: `/api/v1/repositories/${encodeURIComponent(repositoryId)}/drift-issues`,
    params: query,
  });
  return envelope.data;
}

/** Loads one drift issue (API-083). */
export async function getDriftIssue(driftIssueId: string): Promise<DriftIssueView> {
  const envelope = await requestEnvelope<DriftIssueView>({
    method: "GET",
    url: `/api/v1/drift-issues/${encodeURIComponent(driftIssueId)}`,
  });
  return envelope.data;
}

/** Loads the evidence timeline of a drift issue: path, symbol, SHAs and document version (API-085). */
export async function getDriftIssueEvidence(driftIssueId: string): Promise<DriftEvidenceList> {
  const envelope = await requestEnvelope<DriftEvidenceList>({
    method: "GET",
    url: `/api/v1/drift-issues/${encodeURIComponent(driftIssueId)}/evidence`,
  });
  return envelope.data;
}
