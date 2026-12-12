import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, Edit3, History, MessageSquarePlus, RotateCcw } from "lucide-react";
import { useForm } from "react-hook-form";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { ApiProblemError, describeError, getProblemCorrelationId } from "@/api/client/problem";
import { getRepositoryCommit, getRepositoryPullRequest } from "@/api/githubIntegrationApi";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import {
  applyStaffMinorEdit,
  createReviewComment,
  getReviewContext,
  listReviewComments,
  listReviewHistory,
  recordStaffDecision,
} from "@/api/reviewApi";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { RevalidationBanner } from "@/components/shared/RevalidationBanner";
import { SourceFilesDiffPanel, TextLineDiffView } from "@/components/shared/SourceDiffViewer";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import {
  findUniqueProseRange,
  reviewCommentSchema,
  staffMinorEditSchema,
  type ReviewCommentFormValues,
  type StaffMinorEditFormValues,
} from "@/features/workspace/review/schemas";
import { formatDateTime, formatWorkflowLabel, shortId, statusTone } from "@/lib/format";
import { parseFileEvidenceRef } from "@/lib/lineDiff";

type ReviewTab = "content" | "baseline-diff" | "source-diff" | "comments" | "minor-edit" | "history";

export interface ReviewDetailPanelProps {
  versionId: string;
  canReview?: boolean;
}

/**
 * 2-column Staff Review split workbench: left inspection tabs (defaulting to Source Diff when
 * available) paired with an always-visible Evidence Verification and Decision sidebar on the right.
 */
export function ReviewDetailPanel({ versionId, canReview = true }: ReviewDetailPanelProps) {
  const { refreshAccessContext } = useAuth();
  const queryClient = useQueryClient();

  const [activeTab, setActiveTab] = React.useState<ReviewTab>("content");
  const [activeSourceDiffPath, setActiveSourceDiffPath] = React.useState("");
  const [activeEtag, setActiveEtag] = React.useState<string | null>(null);
  const [selectedEvidenceRefs, setSelectedEvidenceRefs] = React.useState<string[]>([]);
  const [rationale, setRationale] = React.useState("");
  const [rationaleError, setRationaleError] = React.useState<string | null>(null);
  const [banner, setBanner] = React.useState<{
    variant: "success" | "danger" | "info";
    text: string;
  } | null>(null);

  const initializedEvidenceVersionRef = React.useRef<string | null>(null);
  const initializedTabVersionRef = React.useRef<string | null>(null);
  const decisionIdempotencyRef = React.useRef<{ payloadKey: string; key: string } | null>(null);

  const commentForm = useForm<ReviewCommentFormValues>({
    resolver: zodResolver(reviewCommentSchema),
    defaultValues: { sectionRef: "", message: "" },
  });

  const minorEditForm = useForm<StaffMinorEditFormValues>({
    resolver: zodResolver(staffMinorEditSchema),
    defaultValues: { expectedText: "", replacementText: "", reason: "" },
  });

  const contextQuery = useQuery({
    queryKey: queryKeys.reviewContext(versionId),
    queryFn: () => getReviewContext(versionId),
    enabled: Boolean(versionId),
  });

  const commentsQuery = useQuery({
    queryKey: queryKeys.reviewComments(versionId, 0, 50),
    queryFn: () => listReviewComments(versionId, 0, 50),
    enabled: Boolean(versionId) && activeTab === "comments",
  });

  const historyQuery = useQuery({
    queryKey: queryKeys.reviewHistory(versionId, 0, 50),
    queryFn: () => listReviewHistory(versionId, 0, 50),
    enabled: Boolean(versionId) && activeTab === "history",
  });

  const binding = contextQuery.data?.data.version.sourceBinding ?? null;
  const isPrBinding =
    binding?.targetKind === "PR" &&
    Boolean(binding.targetRef && /^[1-9][0-9]*$/.test(binding.targetRef));
  const prNumber = isPrBinding ? Number(binding!.targetRef) : 0;
  const bindingRepoId = binding?.repositoryConnectionId ?? "";
  const bindingSha = binding?.headSha ?? "";
  const hasSourceDiff = Boolean(bindingRepoId && (bindingSha || isPrBinding));

  const commitDiffQuery = useQuery({
    queryKey: queryKeys.repoCommitDetail(bindingRepoId, bindingSha, true),
    queryFn: ({ signal }) => getRepositoryCommit(bindingRepoId, bindingSha, true, signal),
    enabled: Boolean(activeTab === "source-diff" && bindingRepoId && bindingSha && !isPrBinding),
    retry: false,
  });

  const prDiffQuery = useQuery({
    queryKey: queryKeys.repoPullRequestDetail(bindingRepoId, prNumber, true),
    queryFn: ({ signal }) => getRepositoryPullRequest(bindingRepoId, prNumber, true, signal),
    enabled: Boolean(activeTab === "source-diff" && bindingRepoId && isPrBinding && prNumber > 0),
    retry: false,
  });

  React.useEffect(() => {
    setBanner(null);
    setSelectedEvidenceRefs([]);
    setActiveSourceDiffPath("");
    setRationale("");
    setRationaleError(null);
    initializedEvidenceVersionRef.current = null;
    initializedTabVersionRef.current = null;
    decisionIdempotencyRef.current = null;
  }, [versionId]);

  React.useEffect(() => {
    if (contextQuery.data) {
      setActiveEtag(contextQuery.data.etag);
      const loadedVersionId = contextQuery.data.data.version.versionId;
      if (initializedEvidenceVersionRef.current !== loadedVersionId) {
        initializedEvidenceVersionRef.current = loadedVersionId;
        setSelectedEvidenceRefs(contextQuery.data.data.evidence.map((item) => item.ref));
      }
      if (initializedTabVersionRef.current !== loadedVersionId) {
        initializedTabVersionRef.current = loadedVersionId;
        const versionBinding = contextQuery.data.data.version.sourceBinding;
        const versionIsPr =
          versionBinding?.targetKind === "PR" &&
          Boolean(versionBinding.targetRef && /^[1-9][0-9]*$/.test(versionBinding.targetRef));
        const versionHasSourceDiff = Boolean(
          versionBinding?.repositoryConnectionId && (versionBinding.headSha || versionIsPr),
        );
        setActiveTab(versionHasSourceDiff ? "source-diff" : "content");
      }
    }
  }, [contextQuery.data]);

  const refreshContextAndRelated = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: queryKeys.reviewContext(versionId) }),
      queryClient.invalidateQueries({ queryKey: queryKeys.reviewHistory(versionId) }),
      queryClient.invalidateQueries({ queryKey: queryKeys.reviewQueue() }),
    ]);
  };

  const handleMutationError = async (err: unknown) => {
    if (isAuthzErrorRequiringRefresh(err)) {
      void refreshAccessContext();
    }
    if (
      err instanceof ApiProblemError &&
      (err.status === 409 || err.status === 412 || err.status === 428)
    ) {
      await queryClient.invalidateQueries({ queryKey: queryKeys.reviewContext(versionId) });
    }
    const baseText =
      err instanceof Error && !(err instanceof ApiProblemError) ? err.message : describeError(err);
    const correlation = getProblemCorrelationId(err);
    setBanner({
      variant: "danger",
      text: correlation ? `${baseText} (Ref: ${shortId(correlation)})` : baseText,
    });
  };

  const commentMutation = useMutation({
    mutationFn: (values: ReviewCommentFormValues) =>
      createReviewComment(versionId, {
        sectionRef: values.sectionRef || null,
        message: values.message,
      }),
    onSuccess: async () => {
      commentForm.reset();
      setBanner({ variant: "success", text: "Review comment added." });
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: queryKeys.reviewComments(versionId) }),
        queryClient.invalidateQueries({ queryKey: queryKeys.reviewHistory(versionId) }),
      ]);
    },
    onError: handleMutationError,
  });

  const minorEditMutation = useMutation({
    mutationFn: async (values: StaffMinorEditFormValues) => {
      const ctx = contextQuery.data?.data;
      if (!ctx || !activeEtag) {
        throw new ApiProblemError({ status: 428, code: "PRECONDITION_REQUIRED" });
      }
      if (!ctx.content || ctx.contentRevisionNo === null) {
        throw new Error("Draft content is unavailable for prose editing.");
      }
      const range = findUniqueProseRange(ctx.content, values.expectedText);
      if (!range.ok) {
        throw new Error(range.message);
      }
      return applyStaffMinorEdit(
        versionId,
        {
          baseContentRevisionNo: ctx.contentRevisionNo,
          corrections: [
            {
              startOffset: range.startOffset,
              endOffset: range.endOffset,
              expectedText: values.expectedText,
              replacementText: values.replacementText,
            },
          ],
          reason: values.reason,
        },
        activeEtag,
      );
    },
    onSuccess: async (updated) => {
      if (updated.etag) {
        setActiveEtag(updated.etag);
      }
      minorEditForm.reset();
      setBanner({ variant: "success", text: "Minor prose correction saved." });
      await refreshContextAndRelated();
    },
    onError: handleMutationError,
  });

  const decisionMutation = useMutation({
    mutationFn: async (action: "PASS" | "RETURN_FOR_REVISION") => {
      if (!activeEtag) {
        throw new ApiProblemError({ status: 428, code: "PRECONDITION_REQUIRED" });
      }
      const trimmedFeedback = rationale.trim();
      const evidenceRefs = action === "PASS" ? selectedEvidenceRefs : [];
      if (action === "PASS" && evidenceRefs.length === 0) {
        throw new Error("Select at least one evidence item to pass this review.");
      }
      if (action === "RETURN_FOR_REVISION" && !trimmedFeedback) {
        throw new Error("Explain what needs revision before returning this draft.");
      }
      const payloadKey = JSON.stringify({
        versionId,
        etag: activeEtag,
        decision: action,
        feedback: trimmedFeedback,
        evidenceRefs,
      });
      if (!decisionIdempotencyRef.current || decisionIdempotencyRef.current.payloadKey !== payloadKey) {
        decisionIdempotencyRef.current = {
          payloadKey,
          key: createIdempotencyKey(),
        };
      }
      return recordStaffDecision(
        versionId,
        {
          decision: action,
          feedback: trimmedFeedback || null,
          evidenceRefs,
        },
        activeEtag,
        decisionIdempotencyRef.current.key,
      );
    },
    onSuccess: async (updated, action) => {
      decisionIdempotencyRef.current = null;
      if (updated.etag) {
        setActiveEtag(updated.etag);
      }
      setRationale("");
      setRationaleError(null);
      setBanner({
        variant: "success",
        text:
          action === "PASS"
            ? "Review passed and forwarded to Manager Approval."
            : "Version returned to Draft for author revision.",
      });
      await refreshContextAndRelated();
    },
    onError: handleMutationError,
  });

  if (contextQuery.isLoading) {
    return <LoadingState label="Loading review context..." />;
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

  const isStaffReviewActive =
    context.version.state === "IN_REVIEW" && context.version.reviewStage === "STAFF_REVIEW";
  const canActOnReview = isStaffReviewActive && canReview;
  const missingPassEvidence = selectedEvidenceRefs.length === 0;

  const toggleEvidenceRef = (ref: string) => {
    setSelectedEvidenceRefs((prev) =>
      prev.includes(ref) ? prev.filter((item) => item !== ref) : [...prev, ref],
    );
  };

  const handleDecisionClick = (action: "PASS" | "RETURN_FOR_REVISION") => {
    setRationaleError(null);
    if (action === "RETURN_FOR_REVISION" && rationale.trim().length === 0) {
      setRationaleError("Explain what needs revision before returning this draft.");
      return;
    }
    if (action === "PASS" && missingPassEvidence) {
      return;
    }
    decisionMutation.mutate(action);
  };

  return (
    <div className="space-y-4">
      {banner ? <Alert variant={banner.variant}>{banner.text}</Alert> : null}

      {context.version.state === "NEEDS_REVALIDATION" ? (
        <RevalidationBanner
          versionId={versionId}
          etag={activeEtag}
          canRevalidate={canReview}
          onRevalidated={async (result) => {
            if (result.etag) {
              setActiveEtag(result.etag);
            }
            if (result.code === "DOCUMENT_REVALIDATED") {
              setBanner({
                variant: "success",
                text: `Source revalidated at ${shortId(result.data.evaluatedHeadSha)}. Version restored to ${formatWorkflowLabel(result.data.resultingReviewStage ?? result.data.resultingState)}.`,
              });
            }
            await refreshContextAndRelated();
          }}
        />
      ) : null}

      {isStaffReviewActive && !canReview ? (
        <Alert variant="info">
          You have read-only access for this review. Staff reviewer permissions are required to comment, edit prose, or record decisions.
        </Alert>
      ) : null}

      {/* Header Metadata Strip */}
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
              <span>Round {context.reviewRound}</span>
              <span>Submitted {formatDateTime(context.submittedAt)}</span>
              {context.version.sourceBinding?.targetRef ? (
                <span className="font-mono-meta">
                  {formatWorkflowLabel(context.version.sourceBinding.targetKind)}:{" "}
                  {context.version.sourceBinding.targetRef}
                  {bindingSha ? ` @ ${shortId(bindingSha)}` : ""}
                </span>
              ) : null}
            </div>
          </div>
        </CardHeader>
      </Card>

      {/* 2-Column split-review layout matching Mockup View 3 */}
      <div className="grid items-start gap-4 lg:grid-cols-[minmax(0,1.35fr)_minmax(320px,0.9fr)]">
        {/* Left: Underline Subtabs (Draft Content / Compare vs Baseline / Source Diff / Comments / Minor Edit / History) */}
        <Card>
          <div
            aria-label="Review inspection tabs"
            className="flex items-center gap-1 overflow-x-auto border-b border-[var(--border-hairline)] px-4"
          >
            {[
              { id: "content" as const, label: "Draft Content" },
              ...(context.baseline?.content != null
                ? [{ id: "baseline-diff" as const, label: "Compare vs Baseline" }]
                : []),
              ...(hasSourceDiff
                ? [
                    {
                      id: "source-diff" as const,
                      label: isPrBinding
                        ? `Source Diff (PR #${prNumber})`
                        : bindingSha
                          ? `Source Diff (${shortId(bindingSha)})`
                          : "Source Diff",
                    },
                  ]
                : []),
              { id: "comments" as const, label: "Comments" },
              { id: "minor-edit" as const, label: "Minor Prose Edit" },
              { id: "history" as const, label: "History" },
            ].map((tab) => (
              <button
                key={tab.id}
                type="button"
                aria-pressed={activeTab === tab.id}
                onClick={() => setActiveTab(tab.id)}
                className={`whitespace-nowrap border-b-2 px-3 py-2.5 text-[13px] transition-colors ${
                  activeTab === tab.id
                    ? "border-[var(--accent-primary)] font-semibold text-[var(--accent-hover)]"
                    : "border-transparent font-medium text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
                }`}
              >
                {tab.label}
              </button>
            ))}
          </div>

          <CardContent className="space-y-4">
            {activeTab === "content" ? (
              <div className="space-y-4">
                {context.template ? (
                  <div className="rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] px-3 py-2 text-xs text-[var(--text-secondary)]">
                    Template: <strong className="text-[var(--text-primary)]">{context.template.name}</strong> ({context.template.documentType} · v{context.template.versionNo})
                  </div>
                ) : null}

                <div className="space-y-1.5">
                  <div className="flex items-center justify-between text-xs text-[var(--text-secondary)]">
                    <span className="font-semibold text-[var(--text-primary)]">Submitted Content</span>
                    {context.contentRevisionNo !== null ? (
                      <span className="font-mono-meta">Content rev {context.contentRevisionNo}</span>
                    ) : null}
                  </div>
                  <pre className="max-h-96 overflow-auto whitespace-pre-wrap rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] p-3 font-mono text-xs leading-relaxed text-[var(--text-primary)]">
                    {context.content ?? "No text content stored on this version."}
                  </pre>
                </div>

                {context.baseline ? (
                  <div className="space-y-1.5">
                    <div className="flex items-center justify-between text-xs text-[var(--text-secondary)]">
                      <span className="font-semibold text-[var(--text-primary)]">
                        Previous Baseline (v{context.baseline.versionNo} · {formatWorkflowLabel(context.baseline.state)})
                      </span>
                      {context.baseline.sourceSha ? (
                        <CopyableId value={context.baseline.sourceSha} />
                      ) : null}
                    </div>
                    <pre className="max-h-48 overflow-auto whitespace-pre-wrap rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-surface)] p-3 font-mono text-xs text-[var(--text-secondary)]">
                      {context.baseline.content ?? "Baseline content not available."}
                    </pre>
                  </div>
                ) : null}
              </div>
            ) : null}

            {activeTab === "baseline-diff" && context.baseline?.content != null ? (
              <TextLineDiffView
                baseLabel={`v${context.baseline.versionNo} (${formatWorkflowLabel(context.baseline.state)})`}
                targetLabel={`v${context.versionNo} (${formatWorkflowLabel(context.version.state)})`}
                baseText={context.baseline.content}
                targetText={context.content ?? ""}
              />
            ) : null}

            {activeTab === "source-diff" ? (
              (isPrBinding && prDiffQuery.isLoading) || (!isPrBinding && commitDiffQuery.isLoading) ? (
                <LoadingState label="Loading repository source diff..." />
              ) : (isPrBinding && prDiffQuery.isError) || (!isPrBinding && commitDiffQuery.isError) ? (
                <ErrorState
                  message={describeError(isPrBinding ? prDiffQuery.error : commitDiffQuery.error)}
                  onRetry={() => void (isPrBinding ? prDiffQuery.refetch() : commitDiffQuery.refetch())}
                />
              ) : isPrBinding &&
                  (!bindingSha || prDiffQuery.data?.headSha?.toLowerCase() !== bindingSha.toLowerCase()) ? (
                <Alert variant="warning">
                  The pull request diff does not match the source commit bound to this version.
                  Verify the bound source before continuing.
                </Alert>
              ) : (
                <SourceFilesDiffPanel
                  heading={
                    isPrBinding
                      ? `Source Diff — PR #${prNumber}`
                      : `Source Diff — ${shortId(bindingSha)}`
                  }
                  files={(isPrBinding ? prDiffQuery.data?.files : commitDiffQuery.data?.files) ?? []}
                  totalFiles={isPrBinding ? prDiffQuery.data?.changedFiles : commitDiffQuery.data?.totalFiles}
                  filesTruncated={
                    isPrBinding
                      ? Boolean(prDiffQuery.data?.filesTruncated)
                      : Boolean(commitDiffQuery.data?.filesTruncated)
                  }
                  activePath={activeSourceDiffPath}
                  onSelectPath={setActiveSourceDiffPath}
                />
              )
            ) : null}

            {activeTab === "comments" ? (
              <div className="space-y-4">
                {canActOnReview ? (
                  <form
                    onSubmit={commentForm.handleSubmit((values) => commentMutation.mutate(values))}
                    className="space-y-3 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] p-3"
                    noValidate
                  >
                    <div className="grid gap-3 sm:grid-cols-2">
                      <div className="space-y-1">
                        <Label htmlFor="review-comment-section">Section (optional)</Label>
                        <Input
                          id="review-comment-section"
                          placeholder="e.g., Architecture / Overview"
                          {...commentForm.register("sectionRef")}
                        />
                        {commentForm.formState.errors.sectionRef ? (
                          <p className="text-xs text-[var(--danger-text)]">
                            {commentForm.formState.errors.sectionRef.message}
                          </p>
                        ) : null}
                      </div>
                    </div>
                    <div className="space-y-1">
                      <Label htmlFor="review-comment-message">Feedback Comment</Label>
                      <Textarea
                        id="review-comment-message"
                        rows={3}
                        placeholder="Leave review feedback for the author or fellow reviewers..."
                        {...commentForm.register("message")}
                      />
                      {commentForm.formState.errors.message ? (
                        <p className="text-xs text-[var(--danger-text)]">
                          {commentForm.formState.errors.message.message}
                        </p>
                      ) : null}
                    </div>
                    <div className="flex justify-end">
                      <Button type="submit" variant="primary" disabled={commentMutation.isPending}>
                        <MessageSquarePlus className="h-3.5 w-3.5" aria-hidden="true" />
                        {commentMutation.isPending ? "Posting..." : "Post Comment"}
                      </Button>
                    </div>
                  </form>
                ) : null}

                {commentsQuery.isLoading ? (
                  <LoadingState label="Loading review comments..." />
                ) : commentsQuery.isError ? (
                  <ErrorState
                    message={describeError(commentsQuery.error)}
                    onRetry={() => void commentsQuery.refetch()}
                  />
                ) : (commentsQuery.data?.items.length ?? 0) === 0 ? (
                  <EmptyState
                    title="No comments yet"
                    description="Feedback posted during review appears chronologically here."
                  />
                ) : (
                  <div className="space-y-2">
                    {commentsQuery.data?.items.map((comment) => (
                      <div
                        key={comment.id}
                        className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-3"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-[var(--text-muted)]">
                          <div className="flex items-center gap-2">
                            <span className="font-mono-meta text-[var(--text-secondary)]">
                              Reviewer {shortId(comment.actorIdentityId)}
                            </span>
                            {comment.sectionRef ? (
                              <Lozenge tone="neutral">{comment.sectionRef}</Lozenge>
                            ) : null}
                          </div>
                          <span>{formatDateTime(comment.createdAt)}</span>
                        </div>
                        <p className="mt-1.5 whitespace-pre-wrap text-[13px] text-[var(--text-primary)]">
                          {comment.message}
                        </p>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            ) : null}

            {activeTab === "minor-edit" ? (
              !canActOnReview ? (
                <Alert variant="info">
                  {!canReview
                    ? "Staff reviewer permissions are required to edit prose during review."
                    : "Minor prose edits are only permitted while this version is in active Staff Review."}
                </Alert>
              ) : (
                <form
                  onSubmit={minorEditForm.handleSubmit((values) => minorEditMutation.mutate(values))}
                  className="space-y-3"
                  noValidate
                >
                  <p className="text-xs text-[var(--text-secondary)]">
                    Correct a unique phrase inside plain prose paragraphs without returning the draft to the author.
                  </p>
                  <div className="space-y-1.5">
                    <Label htmlFor="minor-edit-expected">Exact Prose Phrase to Replace</Label>
                    <Textarea
                      id="minor-edit-expected"
                      rows={2}
                      placeholder="Paste a unique phrase from the draft content..."
                      className="font-mono text-xs"
                      {...minorEditForm.register("expectedText")}
                    />
                    {minorEditForm.formState.errors.expectedText ? (
                      <p className="text-xs text-[var(--danger-text)]">
                        {minorEditForm.formState.errors.expectedText.message}
                      </p>
                    ) : null}
                  </div>

                  <div className="space-y-1.5">
                    <Label htmlFor="minor-edit-replacement">Corrected Text</Label>
                    <Textarea
                      id="minor-edit-replacement"
                      rows={2}
                      placeholder="Enter the corrected wording..."
                      className="font-mono text-xs"
                      {...minorEditForm.register("replacementText")}
                    />
                    {minorEditForm.formState.errors.replacementText ? (
                      <p className="text-xs text-[var(--danger-text)]">
                        {minorEditForm.formState.errors.replacementText.message}
                      </p>
                    ) : null}
                  </div>

                  <div className="space-y-1.5">
                    <Label htmlFor="minor-edit-reason">Edit Reason</Label>
                    <Input
                      id="minor-edit-reason"
                      placeholder="e.g., Fix typo and clarify parameter unit"
                      {...minorEditForm.register("reason")}
                    />
                    {minorEditForm.formState.errors.reason ? (
                      <p className="text-xs text-[var(--danger-text)]">
                        {minorEditForm.formState.errors.reason.message}
                      </p>
                    ) : null}
                  </div>

                  <div className="flex justify-end">
                    <Button
                      type="submit"
                      variant="primary"
                      disabled={minorEditMutation.isPending || !activeEtag}
                    >
                      <Edit3 className="h-3.5 w-3.5" aria-hidden="true" />
                      {minorEditMutation.isPending ? "Applying edit..." : "Apply Prose Correction"}
                    </Button>
                  </div>
                </form>
              )
            ) : null}

            {activeTab === "history" ? (
              historyQuery.isLoading ? (
                <LoadingState label="Loading review history..." />
              ) : historyQuery.isError ? (
                <ErrorState
                  message={describeError(historyQuery.error)}
                  onRetry={() => void historyQuery.refetch()}
                />
              ) : (historyQuery.data?.items.length ?? 0) === 0 ? (
                <EmptyState title="No history entries yet" />
              ) : (
                <div className="space-y-2">
                  {historyQuery.data?.items.map((item) => (
                    <div
                      key={item.id}
                      className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-3 py-2.5 text-xs"
                    >
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div className="flex items-center gap-2">
                          <History className="h-3.5 w-3.5 text-[var(--text-muted)]" aria-hidden="true" />
                          <span className="font-semibold text-[var(--text-primary)]">
                            {formatWorkflowLabel(item.action)}
                          </span>
                          {item.decision ? (
                            <Lozenge tone={statusTone(item.decision)}>
                              {formatWorkflowLabel(item.decision)}
                            </Lozenge>
                          ) : null}
                        </div>
                        <span className="text-[var(--text-muted)]">{formatDateTime(item.occurredAt)}</span>
                      </div>
                      {item.feedback || item.note ? (
                        <p className="mt-1 text-[var(--text-secondary)]">{item.feedback ?? item.note}</p>
                      ) : null}
                    </div>
                  ))}
                </div>
              )
            ) : null}
          </CardContent>
        </Card>

        {/* Right: Always-visible Evidence Verification + Decision Actions */}
        <Card className="lg:sticky lg:top-4">
          <CardHeader>
            <CardTitle className="text-[15px]">Evidence Verification</CardTitle>
            <p className="text-xs text-[var(--text-secondary)]">
              Confirm each linked source artifact matches the updated documentation before passing to Manager Approval.
            </p>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="space-y-2">
              <div className="flex items-center justify-between">
                <span className="text-xs font-semibold text-[var(--text-primary)]">
                  Captured Evidence ({context.evidence.length})
                </span>
                <span className="text-[11px] text-[var(--text-muted)]">
                  {selectedEvidenceRefs.length} selected
                </span>
              </div>

              {context.evidence.length === 0 ? (
                <p className="text-xs text-[var(--text-muted)]">
                  No evidence records attached to this version.
                </p>
              ) : (
                <div className="divide-y divide-[var(--border-hairline)] rounded-[4px] border border-[var(--border-default)]">
                  {context.evidence.map((ev) => {
                    const checked = selectedEvidenceRefs.includes(ev.ref);
                    const parsed = parseFileEvidenceRef(ev.sourceRef);
                    return (
                      <div
                        key={ev.ref}
                        className="flex flex-wrap items-center justify-between gap-2 px-3 py-2.5 text-xs hover:bg-[var(--bg-subtle)]"
                      >
                        <label className="flex min-w-0 flex-1 cursor-pointer items-start gap-2">
                          <input
                            type="checkbox"
                            className="mt-0.5"
                            checked={checked}
                            disabled={!canActOnReview}
                            onChange={() => toggleEvidenceRef(ev.ref)}
                          />
                          <div className="min-w-0 space-y-1">
                            <div className="flex flex-wrap items-center gap-1.5">
                              <Lozenge tone="neutral">{formatWorkflowLabel(ev.kind)}</Lozenge>
                              {parsed?.blobSha ? (
                                <Lozenge mono tone="success">
                                  blob {shortId(parsed.blobSha)}
                                </Lozenge>
                              ) : null}
                            </div>
                            <div className="font-mono-meta break-all text-[11.5px] text-[var(--text-secondary)]">
                              {parsed?.path
                                ? `${parsed.path}${parsed.symbol ? ` · ${parsed.symbol}` : ""}`
                                : ev.sourceRef ?? ev.artifactRef ?? shortId(ev.ref)}
                            </div>
                          </div>
                        </label>

                        {hasSourceDiff ? (
                          <Button
                            type="button"
                            size="sm"
                            onClick={() => {
                              if (parsed?.path) {
                                setActiveSourceDiffPath(parsed.path);
                              }
                              setActiveTab("source-diff");
                            }}
                          >
                            Inspect Diff
                          </Button>
                        ) : null}
                      </div>
                    );
                  })}
                </div>
              )}
            </div>

            {canActOnReview ? (
              <div className="space-y-3 border-t border-[var(--border-hairline)] pt-3">
                <div className="space-y-1.5">
                  <Label htmlFor="staff-decision-feedback">Review Rationale</Label>
                  <Textarea
                    id="staff-decision-feedback"
                    rows={3}
                    value={rationale}
                    onChange={(e) => {
                      setRationale(e.target.value);
                      if (rationaleError && e.target.value.trim().length > 0) {
                        setRationaleError(null);
                      }
                    }}
                    placeholder="Summarize verification notes, or provide required feedback if returning for revision..."
                  />
                  {rationaleError ? (
                    <p className="text-xs text-[var(--danger-text)]">{rationaleError}</p>
                  ) : null}
                </div>

                {missingPassEvidence ? (
                  <p className="text-xs text-[var(--danger-text)]">
                    Select at least one evidence item to pass this review.
                  </p>
                ) : null}

                <div className="flex flex-wrap items-center justify-end gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="dangerOutline"
                    disabled={decisionMutation.isPending || !activeEtag}
                    onClick={() => handleDecisionClick("RETURN_FOR_REVISION")}
                  >
                    <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                    Return for Revision
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="primary"
                    disabled={decisionMutation.isPending || !activeEtag || missingPassEvidence}
                    onClick={() => handleDecisionClick("PASS")}
                  >
                    <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
                    {decisionMutation.isPending ? "Submitting..." : "Pass to Manager Approval"}
                  </Button>
                </div>
              </div>
            ) : null}
          </CardContent>
        </Card>
      </div>
    </div>
  );
}
