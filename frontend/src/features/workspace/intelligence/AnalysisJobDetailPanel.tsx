import { useQuery } from "@tanstack/react-query";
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
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { formatDateTime, formatWorkflowLabel } from "@/lib/format";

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
    case "INCONCLUSIVE":
      return "Chưa kết luận được";
    default:
      return "Chưa có kết quả";
  }
}

function outcomeTone(outcome: AnalysisOutcome | null): "success" | "pending" | "danger" | "neutral" {
  if (outcome === "NO_IMPACT") return "success";
  if (outcome === "ACTIONABLE") return "danger";
  if (outcome === "INCONCLUSIVE") return "pending";
  return "neutral";
}

function FindingRow({ finding }: { finding: AnalysisFindingView }) {
  const loc = finding.location;
  return (
    <li className="rounded-[4px] border border-[var(--border-default)] p-3 text-[13px]">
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
 * Detail of one analysis job: real jobId, target SHA(s), lifecycle status and per-finding evidence.
 * Polls while the job is still in flight.
 */
export function AnalysisJobDetailPanel({ jobId }: { jobId: string }) {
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
          <dl className="grid grid-cols-[140px_1fr] gap-y-2">
            <dt>AI workflow</dt>
            <dd>{ai.state === "PREVIEW" ? "PR preview" : formatWorkflowLabel(ai.state)}</dd>
            {ai.verdict ? <><dt>Assessment</dt><dd>{formatWorkflowLabel(ai.verdict)}</dd></> : null}
            {ai.reason ? <><dt>Reason</dt><dd>{formatWorkflowLabel(ai.reason)}</dd></> : null}
            {ai.confidenceBand ? <><dt>Confidence</dt><dd>{formatWorkflowLabel(ai.confidenceBand)}</dd></> : null}
            {ai.draftVersionId ? <><dt>Controlled Draft</dt><dd><CopyableId value={ai.draftVersionId} full /></dd></> : null}
            {ai.needsAttention ? <><dt>Review</dt><dd>Needs Attention</dd></> : null}
          </dl>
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
                <FindingRow key={finding.findingId} finding={finding} />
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
