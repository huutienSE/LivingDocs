import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, History, RefreshCw, RotateCcw, XCircle } from "lucide-react";
import { useForm } from "react-hook-form";
import {
  getApprovalContext,
  listApprovalHistory,
  recordManagerDecision,
  type ManagerDecisionAction,
} from "@/api/approvalApi";
import { getDocumentVersion } from "@/api/authoringApi";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { ApiProblemError, describeError } from "@/api/client/problem";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import {
  managerDecisionSchema,
  type ManagerDecisionFormValues,
} from "@/features/workspace/approvals/schemas";
import { formatDateTime, formatWorkflowLabel, shortId, statusTone } from "@/lib/format";

type ApprovalTab = "overview" | "decisions" | "history";

export interface ApprovalDetailPanelProps {
  versionId: string;
  canDecide?: boolean;
}

const DECISION_SUCCESS_MESSAGES: Record<ManagerDecisionAction, string> = {
  FINAL_APPROVE: "Version approved.",
  RETURN_TO_STAFF: "Version returned to Staff Review.",
  RETURN_TO_DEVELOPER: "Version returned to Draft for author revision.",
  REJECT: "Version rejected.",
};

/**
 * Detailed Manager Approval inspector for content preview, prior decisions, evidence, history,
 * and final approve / return / reject decisions.
 */
export function ApprovalDetailPanel({ versionId, canDecide = true }: ApprovalDetailPanelProps) {
  const { refreshAccessContext } = useAuth();
  const queryClient = useQueryClient();

  const [activeTab, setActiveTab] = React.useState<ApprovalTab>("overview");
  const [activeEtag, setActiveEtag] = React.useState<string | null>(null);
  const [selectedEvidenceRefs, setSelectedEvidenceRefs] = React.useState<string[]>([]);
  const [banner, setBanner] = React.useState<{
    variant: "success" | "danger" | "info";
    text: string;
  } | null>(null);

  const initializedEvidenceVersionRef = React.useRef<string | null>(null);
  const decisionIdempotencyRef = React.useRef<{ payloadKey: string; key: string } | null>(null);

  const decisionForm = useForm<ManagerDecisionFormValues>({
    resolver: zodResolver(managerDecisionSchema),
    defaultValues: { decision: "FINAL_APPROVE", reason: "" },
  });

  const contextQuery = useQuery({
    queryKey: queryKeys.approvalContext(versionId),
    queryFn: () => getApprovalContext(versionId),
    enabled: Boolean(versionId),
  });

  const versionQuery = useQuery({
    queryKey: queryKeys.documentVersion(versionId),
    queryFn: () => getDocumentVersion(versionId),
    enabled: Boolean(versionId) && activeTab === "overview" && contextQuery.isSuccess,
    retry: false,
  });

  const historyQuery = useQuery({
    queryKey: queryKeys.approvalHistory(versionId, 0, 50),
    queryFn: () => listApprovalHistory(versionId, 0, 50),
    enabled: Boolean(versionId) && activeTab === "history",
  });

  React.useEffect(() => {
    setBanner(null);
    setSelectedEvidenceRefs([]);
    initializedEvidenceVersionRef.current = null;
    decisionIdempotencyRef.current = null;
  }, [versionId]);

  React.useEffect(() => {
    if (contextQuery.data) {
      setActiveEtag(contextQuery.data.etag);
      const loadedVersionId = contextQuery.data.data.version.versionId;
      if (initializedEvidenceVersionRef.current !== loadedVersionId) {
        initializedEvidenceVersionRef.current = loadedVersionId;
        setSelectedEvidenceRefs(contextQuery.data.data.evidence.map((item) => item.evidenceId));
      }
    }
  }, [contextQuery.data]);

  const refreshAll = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: queryKeys.approvalContext(versionId) }),
      queryClient.invalidateQueries({ queryKey: queryKeys.approvalHistory(versionId) }),
      queryClient.invalidateQueries({ queryKey: queryKeys.approvalQueue() }),
      queryClient.invalidateQueries({ queryKey: queryKeys.documentVersion(versionId) }),
    ]);
  };

  const decisionMutation = useMutation({
    mutationFn: async (values: ManagerDecisionFormValues) => {
      if (!activeEtag) {
        throw new ApiProblemError({ status: 428, code: "PRECONDITION_REQUIRED" });
      }
      const trimmedReason = values.reason?.trim() ?? "";
      const payloadKey = JSON.stringify({
        versionId,
        etag: activeEtag,
        decision: values.decision,
        reason: trimmedReason,
        evidenceRefs: selectedEvidenceRefs,
      });
      if (!decisionIdempotencyRef.current || decisionIdempotencyRef.current.payloadKey !== payloadKey) {
        decisionIdempotencyRef.current = {
          payloadKey,
          key: createIdempotencyKey(),
        };
      }
      return recordManagerDecision(
        versionId,
        {
          decision: values.decision,
          reason: trimmedReason || null,
          evidenceRefs: selectedEvidenceRefs,
        },
        activeEtag,
        decisionIdempotencyRef.current.key,
      );
    },
    onSuccess: async (updated, variables) => {
      decisionIdempotencyRef.current = null;
      if (updated.etag) {
        setActiveEtag(updated.etag);
      }
      decisionForm.reset({ decision: "FINAL_APPROVE", reason: "" });
      setBanner({
        variant: "success",
        text: DECISION_SUCCESS_MESSAGES[variables.decision],
      });
      await refreshAll();
    },
    onError: async (err) => {
      if (isAuthzErrorRequiringRefresh(err)) {
        void refreshAccessContext();
      }
      if (
        err instanceof ApiProblemError &&
        (err.status === 409 || err.status === 412 || err.status === 428)
      ) {
        await queryClient.invalidateQueries({ queryKey: queryKeys.approvalContext(versionId) });
      }
      setBanner({
        variant: "danger",
        text: describeError(err),
      });
    },
  });

  if (contextQuery.isLoading) {
    return <LoadingState label="Loading approval context..." />;
  }

  if (contextQuery.isError) {
    return (
      <ErrorState
        message={describeError(contextQuery.error)}
        onRetry={() => void contextQuery.refetch()}
      />
    );
  }

  const context = contextQuery.data?.data;
  if (!context) {
    return null;
  }

  const canActOnApproval = context.awaitingManagerDecision && canDecide;
  const selectedDecision = decisionForm.watch("decision");
  const isFinalApprove = selectedDecision === "FINAL_APPROVE";

  const toggleEvidenceRef = (evidenceId: string) => {
    setSelectedEvidenceRefs((prev) =>
      prev.includes(evidenceId) ? prev.filter((item) => item !== evidenceId) : [...prev, evidenceId],
    );
  };

  return (
    <div className="space-y-4">
      {banner ? <Alert variant={banner.variant}>{banner.text}</Alert> : null}

      {context.version.state === "APPROVED" ? (
        <Alert variant="info">
          This version is approved. Publishing to the documentation portal will be available in a future release.
        </Alert>
      ) : null}

      {context.awaitingManagerDecision && !canDecide ? (
        <Alert variant="info">
          You have read-only access for this version. Manager final approval permissions in this workspace are required to record a decision.
        </Alert>
      ) : null}

      <Card>
        <CardHeader className="flex-row flex-wrap items-start justify-between gap-3">
          <div className="space-y-1.5">
            <div className="flex flex-wrap items-center gap-2">
              <CardTitle className="text-base">{context.documentTitle}</CardTitle>
              <Lozenge mono tone="neutral">
                v{context.versionNo}
              </Lozenge>
              <Lozenge tone={statusTone(context.version.state)}>
                {formatWorkflowLabel(context.version.state)}
              </Lozenge>
              {context.version.reviewStage ? (
                <Lozenge tone={statusTone(context.version.reviewStage)}>
                  {formatWorkflowLabel(context.version.reviewStage)}
                </Lozenge>
              ) : null}
            </div>
            <div className="flex flex-wrap items-center gap-4 text-xs text-[var(--text-secondary)]">
              <span className="inline-flex items-center gap-1">
                Version <CopyableId value={context.version.versionId} />
              </span>
              {context.version.sourceBinding?.targetRef ? (
                <span className="font-mono-meta">
                  {formatWorkflowLabel(context.version.sourceBinding.targetKind)}:{" "}
                  {context.version.sourceBinding.targetRef}
                </span>
              ) : null}
            </div>
          </div>

          <Button onClick={() => void refreshAll()}>
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            Refresh
          </Button>
        </CardHeader>

        <CardContent className="space-y-4">
          <div className="flex w-fit flex-wrap items-center gap-1 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] p-1">
            {(
              [
                { id: "overview", label: "Overview & Evidence" },
                { id: "decisions", label: "Decisions" },
                { id: "history", label: "History" },
              ] as const
            ).map((tab) => (
              <button
                key={tab.id}
                type="button"
                onClick={() => setActiveTab(tab.id)}
                className={`rounded-[3px] px-3 py-1 text-xs font-medium ${
                  activeTab === tab.id
                    ? "bg-[var(--bg-surface)] text-[var(--text-primary)]"
                    : "text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
                }`}
              >
                {tab.label}
              </button>
            ))}
          </div>

          {activeTab === "overview" ? (
            <div className="space-y-4">
              <div className="space-y-1.5">
                <div className="flex items-center justify-between text-xs text-[var(--text-secondary)]">
                  <span className="font-semibold text-[var(--text-primary)]">Document Content</span>
                  {context.currentContent ? (
                    <span className="font-mono-meta">
                      Content rev {context.currentContent.revisionNo}
                    </span>
                  ) : null}
                </div>
                {versionQuery.isLoading ? (
                  <LoadingState label="Loading content preview..." />
                ) : versionQuery.isError ? (
                  <p className="rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] px-3 py-2 text-xs text-[var(--text-muted)]">
                    Content preview is unavailable; inspect version metadata and evidence below.
                  </p>
                ) : (
                  <pre className="max-h-96 overflow-auto whitespace-pre-wrap rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] p-3 font-mono text-xs leading-relaxed text-[var(--text-primary)]">
                    {versionQuery.data?.data.content ?? "No text content stored on this version."}
                  </pre>
                )}
              </div>

              <div className="space-y-2">
                <span className="text-xs font-semibold text-[var(--text-primary)]">
                  Captured Evidence ({context.evidence.length})
                </span>
                {context.evidence.length === 0 ? (
                  <p className="text-xs text-[var(--text-muted)]">
                    No evidence records attached to this version.
                  </p>
                ) : (
                  <div className="divide-y divide-[var(--border-hairline)] rounded-[4px] border border-[var(--border-default)]">
                    {context.evidence.map((ev) => {
                      const checked = selectedEvidenceRefs.includes(ev.evidenceId);
                      return (
                        <label
                          key={ev.evidenceId}
                          className="flex cursor-pointer items-center justify-between gap-3 px-3 py-2 text-xs hover:bg-[var(--bg-subtle)]"
                        >
                          <div className="flex items-center gap-2.5">
                            <input
                              type="checkbox"
                              checked={checked}
                              disabled={!canActOnApproval}
                              onChange={() => toggleEvidenceRef(ev.evidenceId)}
                            />
                            <Lozenge tone="neutral">{formatWorkflowLabel(ev.evidenceType)}</Lozenge>
                            <span className="font-mono-meta text-[var(--text-secondary)]">
                              {ev.sourceRef ?? ev.artifactRef ?? shortId(ev.evidenceId)}
                            </span>
                          </div>
                          <span className="text-[var(--text-muted)]">{formatDateTime(ev.attachedAt)}</span>
                        </label>
                      );
                    })}
                  </div>
                )}
              </div>
            </div>
          ) : null}

          {activeTab === "decisions" ? (
            <div className="space-y-4">
              <div className="space-y-2">
                <h3 className="text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
                  Staff Review Decisions ({context.staffDecisions.length})
                </h3>
                {context.staffDecisions.length === 0 ? (
                  <EmptyState title="No staff decisions recorded" />
                ) : (
                  <div className="space-y-2">
                    {context.staffDecisions.map((item) => (
                      <div
                        key={item.decisionId}
                        className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-3 py-2.5 text-xs"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex items-center gap-2">
                            <Lozenge tone="neutral">Round {item.roundNo}</Lozenge>
                            <Lozenge tone={statusTone(item.decision)}>
                              {formatWorkflowLabel(item.decision)}
                            </Lozenge>
                            <span className="font-mono-meta text-[var(--text-secondary)]">
                              Reviewer {shortId(item.reviewerIdentityId)}
                            </span>
                          </div>
                          <span className="text-[var(--text-muted)]">{formatDateTime(item.decidedAt)}</span>
                        </div>
                        {item.reason ? (
                          <p className="mt-1.5 text-[var(--text-secondary)]">{item.reason}</p>
                        ) : null}
                      </div>
                    ))}
                  </div>
                )}
              </div>

              <div className="space-y-2">
                <h3 className="text-xs font-semibold uppercase tracking-[0.03em] text-[var(--text-secondary)]">
                  Manager Decisions ({context.approvalDecisions.length})
                </h3>
                {context.approvalDecisions.length === 0 ? (
                  <EmptyState title="No manager decisions recorded yet" />
                ) : (
                  <div className="space-y-2">
                    {context.approvalDecisions.map((item) => (
                      <div
                        key={item.decisionId}
                        className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-3 py-2.5 text-xs"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex items-center gap-2">
                            <Lozenge tone="neutral">Round {item.roundNo}</Lozenge>
                            <Lozenge tone={statusTone(item.decision)}>
                              {formatWorkflowLabel(item.decision)}
                            </Lozenge>
                            <span className="font-mono-meta text-[var(--text-secondary)]">
                              Manager {shortId(item.approverIdentityId)}
                            </span>
                          </div>
                          <span className="text-[var(--text-muted)]">{formatDateTime(item.decidedAt)}</span>
                        </div>
                        {item.reason ? (
                          <p className="mt-1.5 text-[var(--text-secondary)]">{item.reason}</p>
                        ) : null}
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </div>
          ) : null}

          {activeTab === "history" ? (
            historyQuery.isLoading ? (
              <LoadingState label="Loading approval history..." />
            ) : historyQuery.isError ? (
              <ErrorState
                message={describeError(historyQuery.error)}
                onRetry={() => void historyQuery.refetch()}
              />
            ) : (historyQuery.data?.items.length ?? 0) === 0 ? (
              <EmptyState title="No approval history entries yet" />
            ) : (
              <div className="space-y-2">
                {historyQuery.data?.items.map((item) => (
                  <div
                    key={item.approvalDecisionId}
                    className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-3 py-2.5 text-xs"
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex flex-wrap items-center gap-2">
                        <History className="h-3.5 w-3.5 text-[var(--text-muted)]" aria-hidden="true" />
                        <Lozenge tone={statusTone(item.decision)}>
                          {formatWorkflowLabel(item.decision)}
                        </Lozenge>
                        <span className="text-[var(--text-secondary)]">Round {item.roundNo}</span>
                        {item.resultingState ? (
                          <span className="text-[var(--text-muted)]">
                            {"-> "}
                            {formatWorkflowLabel(item.resultingState)}
                            {item.resultingStage ? ` (${formatWorkflowLabel(item.resultingStage)})` : ""}
                          </span>
                        ) : null}
                      </div>
                      <span className="text-[var(--text-muted)]">{formatDateTime(item.decidedAt)}</span>
                    </div>
                    {item.reason ? (
                      <p className="mt-1.5 text-[var(--text-secondary)]">{item.reason}</p>
                    ) : null}
                    <p className="mt-1 text-[var(--text-muted)]">
                      {item.evidenceRefs.length} evidence item(s) attached
                    </p>
                  </div>
                ))}
              </div>
            )
          ) : null}
        </CardContent>
      </Card>

      {canActOnApproval ? (
        <Card>
          <CardHeader>
            <CardTitle>Record Manager Decision</CardTitle>
          </CardHeader>
          <CardContent>
            <form
              onSubmit={decisionForm.handleSubmit((values) => decisionMutation.mutate(values))}
              className="space-y-4"
              noValidate
            >
              <div className="flex flex-wrap items-center gap-4">
                {(
                  [
                    { value: "FINAL_APPROVE", label: "Final Approve" },
                    { value: "RETURN_TO_STAFF", label: "Return to Staff" },
                    { value: "RETURN_TO_DEVELOPER", label: "Return to Developer" },
                    { value: "REJECT", label: "Reject Version" },
                  ] as const
                ).map((option) => (
                  <label
                    key={option.value}
                    className="inline-flex cursor-pointer items-center gap-2 text-xs font-medium text-[var(--text-primary)]"
                  >
                    <input
                      type="radio"
                      value={option.value}
                      {...decisionForm.register("decision")}
                    />
                    {option.label}
                  </label>
                ))}
              </div>

              <div className="space-y-1.5">
                <Label htmlFor="manager-decision-reason">
                  {isFinalApprove ? "Approval Note (optional)" : "Reason (required)"}
                </Label>
                <Textarea
                  id="manager-decision-reason"
                  rows={3}
                  placeholder={
                    isFinalApprove
                      ? "Optional confirmation note for the approval record..."
                      : "Explain what needs revision or why this version is being rejected..."
                  }
                  {...decisionForm.register("reason")}
                />
                {decisionForm.formState.errors.reason ? (
                  <p className="text-xs text-[var(--danger-text)]">
                    {decisionForm.formState.errors.reason.message}
                  </p>
                ) : null}
              </div>

              <div className="flex items-center justify-between gap-3">
                <span className="text-xs text-[var(--text-muted)]">
                  {selectedEvidenceRefs.length} evidence item(s) selected
                </span>
                <Button
                  type="submit"
                  variant={isFinalApprove ? "primary" : "dangerOutline"}
                  disabled={decisionMutation.isPending || !activeEtag}
                >
                  {isFinalApprove ? (
                    <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
                  ) : selectedDecision === "REJECT" ? (
                    <XCircle className="h-3.5 w-3.5" aria-hidden="true" />
                  ) : (
                    <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                  )}
                  {decisionMutation.isPending
                    ? "Submitting..."
                    : formatWorkflowLabel(selectedDecision)}
                </Button>
              </div>
            </form>
          </CardContent>
        </Card>
      ) : null}
    </div>
  );
}
