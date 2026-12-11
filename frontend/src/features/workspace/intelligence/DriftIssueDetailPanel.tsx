import { useQuery } from "@tanstack/react-query";
import { describeError } from "@/api/client/problem";
import {
  getDriftIssue,
  getDriftIssueEvidence,
  type DriftEvidenceView,
  type DriftIssueView,
} from "@/api/intelligenceApi";
import { queryKeys } from "@/api/queryKeys";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { formatDateTime, formatWorkflowLabel } from "@/lib/format";

export function severityTone(severity: string | null): "danger" | "pending" | "neutral" {
  if (severity === "CRITICAL" || severity === "HIGH") return "danger";
  if (severity === "MEDIUM") return "pending";
  return "neutral";
}

export function stateTone(state: string): "success" | "pending" | "danger" | "neutral" {
  if (state === "RESOLVED") return "success";
  if (state === "DETECTED" || state === "ANALYZED" || state === "SUGGESTED") return "pending";
  return "neutral";
}

/** Severity badge; an issue whose severity was not evaluated is shown explicitly, never as a level. */
export function SeverityBadge({ issue }: { issue: Pick<DriftIssueView, "severityStatus" | "severity"> }) {
  if (issue.severityStatus === "EVALUATED" && issue.severity) {
    return <Lozenge tone={severityTone(issue.severity)}>{formatWorkflowLabel(issue.severity)}</Lozenge>;
  }
  return <Lozenge tone="neutral">Severity not evaluated</Lozenge>;
}

function EvidenceRow({ item }: { item: DriftEvidenceView }) {
  const loc = item.location;
  return (
    <li className="rounded-[4px] border border-[var(--border-default)] p-3 text-[13px]">
      <div className="flex flex-wrap items-center gap-2">
        <Lozenge tone="neutral">{formatWorkflowLabel(item.observationKind)}</Lozenge>
        <Lozenge tone={item.impactOutcome === "NO_IMPACT" ? "success" : "pending"}>
          {item.impactOutcome === "NO_IMPACT" ? "Không phải drift" : formatWorkflowLabel(item.impactOutcome)}
        </Lozenge>
        <Lozenge tone="neutral">Evidence {formatWorkflowLabel(item.evidenceStatus)}</Lozenge>
        <span className="text-xs text-[var(--text-secondary)]">{formatDateTime(item.observedAt)}</span>
      </div>
      {loc ? (
        <p className="mt-2 font-mono-meta text-xs text-[var(--text-primary)]">
          {loc.sourcePath}
          {loc.symbol ? ` · ${loc.symbol}` : ""}
          {loc.startLine ? ` · L${loc.startLine}${loc.endLine ? `–${loc.endLine}` : ""}` : ""}
        </p>
      ) : null}
      <dl className="mt-2 grid grid-cols-[150px_1fr] gap-y-1 text-xs">
        <dt className="text-[var(--text-muted)]">Source SHA (evaluated)</dt>
        <dd><CopyableId value={item.evaluatedTargetSha} full /></dd>
        <dt className="text-[var(--text-muted)]">Document bound SHA</dt>
        <dd><CopyableId value={item.documentBoundSha} full /></dd>
        <dt className="text-[var(--text-muted)]">Document version</dt>
        <dd>v{item.documentVersion}</dd>
        <dt className="text-[var(--text-muted)]">Reason</dt>
        <dd>{formatWorkflowLabel(item.primaryReason)}</dd>
      </dl>
    </li>
  );
}

/** Drift issue detail with its evidence timeline (path, symbol, SHAs, document version). */
export function DriftIssueDetailPanel({ driftIssueId }: { driftIssueId: string }) {
  const issueQuery = useQuery({
    queryKey: queryKeys.driftIssue(driftIssueId),
    queryFn: () => getDriftIssue(driftIssueId),
  });
  const evidenceQuery = useQuery({
    queryKey: queryKeys.driftEvidence(driftIssueId),
    queryFn: () => getDriftIssueEvidence(driftIssueId),
    enabled: issueQuery.isSuccess,
  });

  if (issueQuery.isLoading) return <LoadingState label="Loading drift issue..." />;
  if (issueQuery.isError) {
    return <ErrorState message={describeError(issueQuery.error)} onRetry={() => void issueQuery.refetch()} />;
  }
  const issue = issueQuery.data;
  if (!issue) return null;

  return (
    <Card>
      <CardHeader>
        <CardTitle>Drift issue</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3 text-[13px]">
        <dl className="grid grid-cols-[150px_1fr] gap-y-2">
          <dt className="text-[var(--text-muted)]">Issue ID</dt>
          <dd><CopyableId value={issue.driftIssueId} full /></dd>
          <dt className="text-[var(--text-muted)]">State</dt>
          <dd><Lozenge tone={stateTone(issue.state)}>{formatWorkflowLabel(issue.state)}</Lozenge></dd>
          <dt className="text-[var(--text-muted)]">Classification</dt>
          <dd>{issue.driftClassification ? formatWorkflowLabel(issue.driftClassification) : "—"}</dd>
          <dt className="text-[var(--text-muted)]">Severity</dt>
          <dd><SeverityBadge issue={issue} /></dd>
          <dt className="text-[var(--text-muted)]">Target</dt>
          <dd className="font-mono-meta text-xs">{formatWorkflowLabel(issue.targetKind)} · {issue.targetRef}</dd>
          <dt className="text-[var(--text-muted)]">Document</dt>
          <dd><CopyableId value={issue.documentId} /> · v{issue.documentVersion}</dd>
          <dt className="text-[var(--text-muted)]">Opened at SHA</dt>
          <dd><CopyableId value={issue.openedAtSha} /></dd>
          <dt className="text-[var(--text-muted)]">Last observed SHA</dt>
          <dd><CopyableId value={issue.lastObservedSha} /></dd>
          <dt className="text-[var(--text-muted)]">Last consistent SHA</dt>
          <dd>{issue.lastConsistentSha ? <CopyableId value={issue.lastConsistentSha} /> : "—"}</dd>
          <dt className="text-[var(--text-muted)]">Last observed</dt>
          <dd className="text-xs text-[var(--text-secondary)]">{formatDateTime(issue.lastObservedAt)}</dd>
        </dl>

        {evidenceQuery.isLoading ? (
          <LoadingState label="Loading evidence..." />
        ) : evidenceQuery.isError ? (
          <ErrorState message={describeError(evidenceQuery.error)} onRetry={() => void evidenceQuery.refetch()} />
        ) : (evidenceQuery.data?.items.length ?? 0) === 0 ? (
          <EmptyState title="No evidence" description="No evidence has been recorded for this drift issue." />
        ) : (
          <ul className="space-y-2" aria-label="Evidence">
            {evidenceQuery.data?.items.map((item) => (
              <EvidenceRow key={`${item.findingId}-${item.observedAt}`} item={item} />
            ))}
          </ul>
        )}
      </CardContent>
    </Card>
  );
}
