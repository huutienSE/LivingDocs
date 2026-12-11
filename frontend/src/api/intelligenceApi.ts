import { requestEnvelope } from "@/api/client/envelope";

// Types mirror contracts/openapi/s03-intelligence.yaml (API-078/079/081, PROPOSED).

export type AnalysisTargetKind = "PULL_REQUEST" | "TRACKED_BRANCH";
export type AnalysisJobStatus = "CLAIMED" | "COMPLETED" | "SUPPRESSED" | "FAILED" | "RETRY_PENDING";
export type AnalysisOutcome = "ACTIONABLE" | "NO_IMPACT" | "INCONCLUSIVE";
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

export interface AnalysisJobView {
  jobId: string;
  repositoryId: string;
  workspaceId: string;
  sourceBinding: SourceBinding;
  comparisonIntent: "REVISION_COMPARISON" | "INITIAL_ASSESSMENT";
  status: AnalysisJobStatus;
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
export const IN_FLIGHT_JOB_STATUSES: readonly AnalysisJobStatus[] = ["CLAIMED", "RETRY_PENDING"];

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
