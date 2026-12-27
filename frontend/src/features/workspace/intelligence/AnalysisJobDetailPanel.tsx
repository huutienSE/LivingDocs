import { useQuery } from "@tanstack/react-query";
import { Link, useParams } from "react-router-dom";
import { describeError } from "@/api/client/problem";
import {
  getAnalysisJob,
  getAnalysisJobEvidence,
  IN_FLIGHT_JOB_STATUSES,
  IN_FLIGHT_AI_WORKFLOW_STATES,
  type AnalysisFindingView,
  type AnalysisOutcome,
} from "@/api/intelligenceApi";
import { queryKeys } from "@/api/queryKeys";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { formatDateTime, formatWorkflowLabel, statusTone } from "@/lib/format";

export function jobStatusTone(status: string): "success" | "pending" | "danger" | "neutral" {
  switch (status) {
    case "COMPLETED":
      return "success";
    case "QUEUED":
    case "CLAIMED":
    case "RETRY_PENDING":
      return "pending";
    case "FAILED":
      return "danger";
    default:
      return "neutral";
  }
}

export function outcomeLabel(outcome: AnalysisOutcome | null): string {
  switch (outcome) {
    case "NO_IMPACT":
      return "Không có drift (no impact)";
    case "ACTIONABLE":
      return "Có drift cần xử lý";
    case "RESOLVED":
      return "Đã xử lý drift (resolved)";
    case "INCONCLUSIVE":
      return "Chưa kết luận được";
    default:
      return "Chưa có kết quả";
  }
}

function outcomeTone(outcome: AnalysisOutcome | null): "success" | "pending" | "danger" | "neutral" {
  if (outcome === "NO_IMPACT" || outcome === "RESOLVED") return "success";
  if (outcome === "ACTIONABLE") return "danger";
  if (outcome === "INCONCLUSIVE") return "pending";
  return "neutral";
}

function confidenceTone(band: string | null): "success" | "pending" | "danger" | "neutral" {
  if (band === "HIGH") return "success";
  if (band === "MEDIUM") return "pending";
  if (band === "LOW") return "danger";
  return "neutral";
}

function FindingRow({
  finding,
  workspaceId,
  repositoryId,
}: {
  finding: AnalysisFindingView;
  workspaceId?: string;
  repositoryId: string;
}) {
  const loc = finding.location;
  return (
    <li className="rounded-[4px] border border-[var(--border-default)] p-3 text-[13px]">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2">
          <Lozenge tone={outcomeTone(finding.impactOutcome)}>{formatWorkflowLabel(finding.impactOutcome)}</Lozenge>
          {finding.driftClassification ? (
            <Lozenge tone="neutral">{formatWorkflowLabel(finding.driftClassification)}</Lozenge>
          ) : null}
          {finding.severityStatus === "EVALUATED" && finding.severity ? (
            <Lozenge tone="danger">{formatWorkflowLabel(finding.severity)}</Lozenge>
          ) : (
            <Lozenge tone="neutral">Severity not evaluated</Lozenge>
          )}
          <Lozenge tone="neutral">Evidence {formatWorkflowLabel(finding.evidenceStatus)}</Lozenge>
        </div>
        {finding.driftIssueId && workspaceId ? (
          <Link
            to={`/workspaces/${workspaceId}/repositories/${repositoryId}/drift-issues?issueId=${encodeURIComponent(finding.driftIssueId)}`}
            className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
          >
            Open Drift Issue
          </Link>
        ) : null}
      </div>
      <p className="mt-2 text-[var(--text-secondary)]">Reason: {formatWorkflowLabel(finding.primaryReason)}</p>
      {loc ? (
        <p className="mt-1 font-mono-meta text-xs text-[var(--text-primary)]">
          {loc.sourcePath}
          {loc.symbol ? ` · ${loc.symbol}` : ""}
          {loc.startLine ? ` · L${loc.startLine}${loc.endLine ? `–${loc.endLine}` : ""}` : ""}
        </p>
      ) : null}
    </li>
  );
}

/**
 * Detail of one analysis job: real jobId, target SHA(s), lifecycle status, AI workflow links,
 * and per-finding evidence. Polls while the job is still in flight.
 */
export function AnalysisJobDetailPanel({
  jobId,
  workspaceId: workspaceIdProp,
}: {
  jobId: string;
  workspaceId?: string;
}) {
  const params = useParams<{ workspaceId?: string }>();
  const resolvedWorkspaceId = workspaceIdProp ?? params.workspaceId;

  const jobQuery = useQuery({
    queryKey: queryKeys.analysisJob(jobId),
    queryFn: () => getAnalysisJob(jobId),
    refetchInterval: (query) => {
      const status = query.state.data?.status;
      const aiState = query.state.data?.aiWorkflow?.state;
      return ((status && IN_FLIGHT_JOB_STATUSES.includes(status))
        || (aiState && IN_FLIGHT_AI_WORKFLOW_STATES.includes(aiState))) ? 5000 : false;
    },
  });
  const evidenceQuery = useQuery({
    queryKey: queryKeys.analysisJobEvidence(jobId),
    queryFn: () => getAnalysisJobEvidence(jobId),
    enabled: jobQuery.data?.status === "COMPLETED",
  });

  if (jobQuery.isLoading) return <LoadingState label="Loading analysis job..." />;
  if (jobQuery.isError) {
    return <ErrorState message={describeError(jobQuery.error)} onRetry={() => void jobQuery.refetch()} />;
  }
  const job = jobQuery.data;
  if (!job) return null;
  const binding = job.sourceBinding;
  const ai = job.aiWorkflow;
  const aiRequiresAttentionGuard = Boolean(
    ai &&
      (ai.confidenceBand === "LOW" ||
        ai.state === "INCONCLUSIVE" ||
        ai.state === "STALE" ||
        ai.state === "BLOCKED" ||
        ai.state === "TIMED_OUT"),
  );

  return (
    <Card>
      <CardHeader>
        <CardTitle>Analysis job</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3 text-[13px]">
        <dl className="grid grid-cols-[140px_1fr] gap-y-2">
          <dt className="text-[var(--text-muted)]">Job ID</dt>
          <dd><CopyableId value={job.jobId} full /></dd>
          <dt className="text-[var(--text-muted)]">Status</dt>
          <dd><Lozenge tone={jobStatusTone(job.status)}>{formatWorkflowLabel(job.status)}</Lozenge></dd>
          <dt className="text-[var(--text-muted)]">Target</dt>
          <dd className="font-mono-meta text-xs">{formatWorkflowLabel(binding.targetKind)} · {binding.targetRef}</dd>
          <dt className="text-[var(--text-muted)]">Target SHA</dt>
          <dd><CopyableId value={binding.targetSha} full /></dd>
          <dt className="text-[var(--text-muted)]">Compared against</dt>
          <dd>{binding.comparisonBeforeSha ? <CopyableId value={binding.comparisonBeforeSha} /> : "— (initial assessment)"}</dd>
          <dt className="text-[var(--text-muted)]">Outcome</dt>
          <dd><Lozenge tone={outcomeTone(job.overallOutcome)}>{outcomeLabel(job.overallOutcome)}</Lozenge></dd>
          <dt className="text-[var(--text-muted)]">Updated</dt>
          <dd className="text-xs text-[var(--text-secondary)]">{formatDateTime(job.updatedAt)}</dd>
        </dl>

        {ai ? (
          <div className="space-y-2 rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-3">
            <dl className="grid grid-cols-[140px_1fr] gap-y-2">
              <dt className="text-[var(--text-muted)]">AI workflow</dt>
              <dd>
                <Lozenge tone={statusTone(ai.state)}>
                  {ai.state === "PREVIEW" ? "PR preview" : formatWorkflowLabel(ai.state)}
                </Lozenge>
              </dd>
              {ai.verdict ? (
                <>
                  <dt className="text-[var(--text-muted)]">Assessment</dt>
                  <dd>{formatWorkflowLabel(ai.verdict)}</dd>
                </>
              ) : null}
              {ai.reason ? (
                <>
                  <dt className="text-[var(--text-muted)]">Reason</dt>
                  <dd>{formatWorkflowLabel(ai.reason)}</dd>
                </>
              ) : null}
              {ai.confidenceBand ? (
                <>
                  <dt className="text-[var(--text-muted)]">Confidence</dt>
                  <dd>
                    <Lozenge tone={confidenceTone(ai.confidenceBand)}>
                      {formatWorkflowLabel(ai.confidenceBand)}
                    </Lozenge>
                  </dd>
                </>
              ) : null}
              {ai.draftVersionId ? (
                <>
                  <dt className="text-[var(--text-muted)]">Controlled Draft</dt>
                  <dd className="flex flex-wrap items-center gap-2.5">
                    <CopyableId value={ai.draftVersionId} full />
                    {resolvedWorkspaceId ? (
                      <>
                        <Link
                          to={`/workspaces/${resolvedWorkspaceId}/review?versionId=${encodeURIComponent(ai.draftVersionId)}`}
                          className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                        >
                          Inspect in Staff Review
                        </Link>
                        <Link
                          to={`/workspaces/${resolvedWorkspaceId}/approvals?versionId=${encodeURIComponent(ai.draftVersionId)}`}
                          className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                        >
                          Inspect in Approvals
                        </Link>
                      </>
                    ) : null}
                  </dd>
                </>
              ) : null}
              {ai.needsAttention ? (
                <>
                  <dt className="text-[var(--text-muted)]">Review</dt>
                  <dd>
                    <Lozenge tone="pending">Needs Attention</Lozenge>
                  </dd>
                </>
              ) : null}
            </dl>
            {ai.state === "PREVIEW" && ai.previewPatch ? (
              <section aria-label="Proposed document update" className="space-y-2">
                <p className="font-medium">{ai.previewPatch.sectionPath.join(" / ")}</p>
                {ai.previewPatch.claims.map((claim) => (
                  <blockquote key={claim.evidenceId} className="text-[var(--text-secondary)]">
                    <p>{claim.documentQuote}</p>
                    <cite>{claim.sourcePath}</cite>
                  </blockquote>
                ))}
                <pre className="whitespace-pre-wrap break-words">{ai.previewPatch.replacementMarkdown}</pre>
              </section>
            ) : null}
            {aiRequiresAttentionGuard ? (
              <Alert variant="warning">
                Automated proposal cannot bypass Staff Review or Manager Approval and requires explicit human verification.
              </Alert>
            ) : null}
          </div>
        ) : null}

        {job.status === "COMPLETED" ? (
          evidenceQuery.isLoading ? (
            <LoadingState label="Loading evidence..." />
          ) : evidenceQuery.isError ? (
            <ErrorState message={describeError(evidenceQuery.error)} onRetry={() => void evidenceQuery.refetch()} />
          ) : (evidenceQuery.data?.items.length ?? 0) === 0 ? (
            <EmptyState title="No findings" description="This job produced no per-finding evidence." />
          ) : (
            <ul className="space-y-2" aria-label="Findings">
              {evidenceQuery.data?.items.map((finding) => (
                <FindingRow
                  key={finding.findingId}
                  finding={finding}
                  workspaceId={resolvedWorkspaceId}
                  repositoryId={job.repositoryId}
                />
              ))}
            </ul>
          )
        ) : (
          <p className="text-[var(--text-secondary)]">
            Evidence is available once the job is completed.
          </p>
        )}
      </CardContent>
    </Card>
  );
}
