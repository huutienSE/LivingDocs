import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery } from "@tanstack/react-query";
import { GitCommitHorizontal, GitPullRequest, X } from "lucide-react";
import { useForm } from "react-hook-form";
import {
  createDraft,
  type DocumentDraftCreatedResponse,
  type DraftSourceLinkInput,
} from "@/api/authoringApi";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { describeError } from "@/api/client/problem";
import {
  getRepositoryCommit,
  getRepositoryPullRequest,
  listRepositoryCommits,
  listRepositoryPullRequests,
  type SourceDiffFileView,
} from "@/api/githubIntegrationApi";
import { queryKeys } from "@/api/queryKeys";
import { Lozenge } from "@/components/shared/Lozenge";
import { SourceFilesDiffPanel } from "@/components/shared/SourceDiffViewer";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Textarea } from "@/components/ui/textarea";
import {
  createDraftSchema,
  MAX_DRAFT_CONTENT_BYTES,
  type CreateDraftFormValues,
} from "@/features/workspace/documents/schemas";
import { formatDateTime, shortId, utf8ByteLength } from "@/lib/format";

export interface CreateDraftDialogProps {
  open: boolean;
  documentId: string;
  repositoryConnectionId?: string | null;
  repositoryLabel?: string | null;
  defaultBranch?: string | null;
  onClose: () => void;
  onCreated: (draft: DocumentDraftCreatedResponse) => void;
}

interface SelectedSourceLinkState {
  sourcePath: string;
  symbol: string;
}

const MAX_DRAFT_SOURCE_LINKS = 50;

function toBranchRef(branch: string | null | undefined): string {
  const trimmed = branch?.trim();
  if (!trimmed) {
    return "refs/heads/main";
  }
  return trimmed.startsWith("refs/") ? trimmed : `refs/heads/${trimmed}`;
}

/**
 * Modal workbench for anchoring and creating a new manual draft version on a tracked branch or pull
 * request, with a top Source Target picker card and 2-pane diff + authoring editor below.
 */
export function CreateDraftDialog({
  open,
  documentId,
  repositoryConnectionId,
  repositoryLabel,
  defaultBranch,
  onClose,
  onCreated,
}: CreateDraftDialogProps) {
  const idempotencyRef = React.useRef<{ payloadKey: string; key: string } | null>(null);
  const initialBranchRef = React.useMemo(() => toBranchRef(defaultBranch), [defaultBranch]);

  const form = useForm<CreateDraftFormValues>({
    resolver: zodResolver(createDraftSchema),
    defaultValues: {
      targetKind: "TRACKED_BRANCH",
      targetRef: initialBranchRef,
      sourceRelationship: "CODE_RELATED",
      contentFormat: "MARKDOWN",
      explicitSha: "",
      content: "# Overview\n\nDescribe the behavior, configuration, and verification steps.\n",
    },
  });

  const [selectedCommitSha, setSelectedCommitSha] = React.useState<string>("");
  const [selectedPrNumber, setSelectedPrNumber] = React.useState<number | null>(null);
  const [activeDiffPath, setActiveDiffPath] = React.useState<string>("");
  const [selectedLinks, setSelectedLinks] = React.useState<SelectedSourceLinkState[]>([]);
  const [linkLimitNotice, setLinkLimitNotice] = React.useState<string | null>(null);

  const contentValue = form.watch("content") ?? "";
  const targetKind = form.watch("targetKind");
  const targetRefValue = form.watch("targetRef") ?? "";
  const byteCount = utf8ByteLength(contentValue);
  const hasRepoBrowser = Boolean(repositoryConnectionId);

  const commitsQuery = useQuery({
    queryKey: queryKeys.repoCommitsList(
      repositoryConnectionId ?? "",
      targetKind === "TRACKED_BRANCH" ? targetRefValue.trim() || initialBranchRef : initialBranchRef,
      0,
      15,
    ),
    queryFn: ({ signal }) =>
      listRepositoryCommits(
        repositoryConnectionId!,
        {
          ref: targetRefValue.startsWith("refs/") ? targetRefValue.trim() : initialBranchRef,
          page: 0,
          size: 15,
        },
        signal,
      ),
    enabled: Boolean(open && repositoryConnectionId && targetKind === "TRACKED_BRANCH"),
    retry: false,
  });

  const prsQuery = useQuery({
    queryKey: queryKeys.repoPullRequestsList(repositoryConnectionId ?? "", "open", 0, 15),
    queryFn: ({ signal }) =>
      listRepositoryPullRequests(
        repositoryConnectionId!,
        { state: "open", page: 0, size: 15 },
        signal,
      ),
    enabled: Boolean(open && repositoryConnectionId && targetKind === "PR"),
    retry: false,
  });

  const headCommitSha = commitsQuery.data?.items[0]?.sha ?? "";
  const isViewingHistoricalCommit = Boolean(
    targetKind === "TRACKED_BRANCH" &&
      selectedCommitSha &&
      headCommitSha &&
      selectedCommitSha !== headCommitSha,
  );

  React.useEffect(() => {
    const items = commitsQuery.data?.items ?? [];
    if (
      open &&
      targetKind === "TRACKED_BRANCH" &&
      items.length > 0 &&
      (!selectedCommitSha || !items.some((c) => c.sha === selectedCommitSha))
    ) {
      const latest = items[0];
      setSelectedCommitSha(latest.sha);
      form.setValue("explicitSha", latest.sha, { shouldValidate: true });
    }
  }, [open, targetKind, commitsQuery.data, selectedCommitSha]); // eslint-disable-line react-hooks/exhaustive-deps

  React.useEffect(() => {
    const items = prsQuery.data?.items ?? [];
    if (open && targetKind === "PR" && items.length > 0 && selectedPrNumber === null) {
      const first = items[0];
      setSelectedPrNumber(first.number);
      form.setValue("targetRef", String(first.number), { shouldValidate: true });
      form.setValue("explicitSha", first.headSha, { shouldValidate: true });
    }
  }, [open, targetKind, prsQuery.data, selectedPrNumber]); // eslint-disable-line react-hooks/exhaustive-deps

  const commitDetailQuery = useQuery({
    queryKey: queryKeys.repoCommitDetail(repositoryConnectionId ?? "", selectedCommitSha, true),
    queryFn: ({ signal }) => getRepositoryCommit(repositoryConnectionId!, selectedCommitSha, true, signal),
    enabled: Boolean(open && repositoryConnectionId && targetKind === "TRACKED_BRANCH" && selectedCommitSha),
    retry: false,
  });

  const prDetailQuery = useQuery({
    queryKey: queryKeys.repoPullRequestDetail(
      repositoryConnectionId ?? "",
      selectedPrNumber ?? 0,
      true,
    ),
    queryFn: ({ signal }) => getRepositoryPullRequest(repositoryConnectionId!, selectedPrNumber!, true, signal),
    enabled: Boolean(open && repositoryConnectionId && targetKind === "PR" && selectedPrNumber !== null),
    retry: false,
  });

  const activeDiffFiles = React.useMemo<SourceDiffFileView[]>(() => {
    if (targetKind === "PR") {
      return prDetailQuery.data?.files ?? [];
    }
    return commitDetailQuery.data?.files ?? [];
  }, [targetKind, prDetailQuery.data?.files, commitDetailQuery.data?.files]);

  const activeDiffTruncated =
    targetKind === "PR"
      ? Boolean(prDetailQuery.data?.filesTruncated)
      : Boolean(commitDetailQuery.data?.filesTruncated);

  const activeDiffTotal =
    targetKind === "PR" ? prDetailQuery.data?.changedFiles : commitDetailQuery.data?.totalFiles;

  const selectedPathSet = React.useMemo(
    () => new Set(selectedLinks.map((item) => item.sourcePath)),
    [selectedLinks],
  );

  const toggleSourceFileLink = (file: SourceDiffFileView) => {
    setLinkLimitNotice(null);
    setSelectedLinks((prev) => {
      if (prev.some((item) => item.sourcePath === file.path)) {
        return prev.filter((item) => item.sourcePath !== file.path);
      }
      if (prev.length >= MAX_DRAFT_SOURCE_LINKS) {
        setLinkLimitNotice(`At most ${MAX_DRAFT_SOURCE_LINKS} source links can be attached to a draft.`);
        return prev;
      }
      return [...prev, { sourcePath: file.path, symbol: "" }];
    });
    setActiveDiffPath(file.path);
  };

  const updateLinkSymbol = (sourcePath: string, symbol: string) => {
    setSelectedLinks((prev) =>
      prev.map((item) => (item.sourcePath === sourcePath ? { ...item, symbol } : item)),
    );
  };

  const removeSelectedLink = (sourcePath: string) => {
    setLinkLimitNotice(null);
    setSelectedLinks((prev) => prev.filter((item) => item.sourcePath !== sourcePath));
  };

  const mutation = useMutation({
    mutationFn: async (values: CreateDraftFormValues) => {
      const normalizedSha = values.explicitSha?.trim() ? values.explicitSha.trim() : null;
      const sourceLinksPayload: DraftSourceLinkInput[] | undefined =
        selectedLinks.length > 0
          ? selectedLinks.map((item) => ({
              sourcePath: item.sourcePath,
              symbol: item.symbol.trim() ? item.symbol.trim() : null,
            }))
          : undefined;
      const payloadKey = JSON.stringify({
        documentId,
        targetKind: values.targetKind,
        targetRef: values.targetRef,
        sourceRelationship: values.sourceRelationship,
        contentFormat: values.contentFormat,
        explicitSha: normalizedSha,
        content: values.content,
        sourceLinks: sourceLinksPayload ?? null,
      });
      if (!idempotencyRef.current || idempotencyRef.current.payloadKey !== payloadKey) {
        idempotencyRef.current = {
          payloadKey,
          key: createIdempotencyKey(),
        };
      }
      return createDraft(
        documentId,
        {
          content: values.content,
          contentFormat: values.contentFormat,
          targetKind: values.targetKind,
          targetRef: values.targetRef,
          explicitSha: normalizedSha,
          sourceRelationship: values.sourceRelationship,
          sourceLinks: sourceLinksPayload,
        },
        idempotencyRef.current.key,
      );
    },
    onSuccess: (created) => {
      idempotencyRef.current = null;
      onCreated(created);
      onClose();
    },
  });

  React.useEffect(() => {
    if (!open) {
      mutation.reset();
      setSelectedCommitSha("");
      setSelectedPrNumber(null);
      setActiveDiffPath("");
      setSelectedLinks([]);
      setLinkLimitNotice(null);
    }
  }, [open]); // eslint-disable-line react-hooks/exhaustive-deps

  const switchTargetKind = (nextKind: "TRACKED_BRANCH" | "PR") => {
    if (nextKind === targetKind) {
      return;
    }
    form.setValue("targetKind", nextKind, { shouldValidate: true });
    setActiveDiffPath("");
    if (nextKind === "TRACKED_BRANCH") {
      setSelectedPrNumber(null);
      setSelectedCommitSha("");
      form.setValue("targetRef", initialBranchRef, { shouldValidate: true });
      form.setValue("explicitSha", "", { shouldValidate: true });
    } else {
      setSelectedCommitSha("");
      setSelectedPrNumber(null);
      if (targetRefValue.startsWith("refs/") || !targetRefValue.trim()) {
        form.setValue("targetRef", "");
      }
      form.setValue("explicitSha", "", { shouldValidate: true });
    }
  };

  const handleSelectCommit = (sha: string) => {
    setSelectedCommitSha(sha);
    setActiveDiffPath("");
    form.setValue("explicitSha", headCommitSha || sha, { shouldValidate: true });
  };

  const handleSelectPr = (prNumber: number, headSha: string) => {
    setSelectedPrNumber(prNumber);
    setActiveDiffPath("");
    form.setValue("targetRef", String(prNumber), { shouldValidate: true });
    form.setValue("explicitSha", headSha, { shouldValidate: true });
  };

  const isShaReadOnly =
    hasRepoBrowser &&
    ((targetKind === "TRACKED_BRANCH" && Boolean(headCommitSha) && !commitsQuery.isError) ||
      (targetKind === "PR" && selectedPrNumber !== null && !prsQuery.isError));

  const targetRefRegistration = form.register("targetRef", {
    onChange: () => {
      if (targetKind === "TRACKED_BRANCH") {
        setSelectedCommitSha("");
        setActiveDiffPath("");
      }
    },
  });

  return (
    <Dialog
      open={open}
      onClose={onClose}
      title="New Draft Version"
      description={
        repositoryLabel
          ? `Select a commit or pull request from ${repositoryLabel}, inspect changed files, and link verified source evidence while authoring.`
          : "Select a repository branch or pull request and capture initial verified draft content."
      }
      maxWidthClassName={hasRepoBrowser ? "max-w-6xl" : "max-w-2xl"}
      footer={
        <>
          <Button type="button" onClick={onClose} disabled={mutation.isPending}>
            Cancel
          </Button>
          <Button
            type="submit"
            form="create-draft-form"
            variant="primary"
            disabled={mutation.isPending}
          >
            {mutation.isPending ? "Creating draft..." : "Create Draft"}
          </Button>
        </>
      }
    >
      <form
        id="create-draft-form"
        onSubmit={form.handleSubmit((values) => mutation.mutate(values))}
        className="max-h-[72vh] space-y-4 overflow-y-auto pr-1"
        noValidate
      >
        {mutation.isError ? (
          <Alert variant="danger">{describeError(mutation.error)}</Alert>
        ) : null}

        {/* Full-Width Source Target Selector Card */}
        <div className="space-y-3 rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap items-center gap-2.5">
              <span className="text-xs font-semibold text-[var(--text-primary)]">
                Source Target:
              </span>
              <div
                role="tablist"
                aria-label="Source target kind"
                className="inline-grid grid-cols-2 gap-0.5 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-subtle)] p-0.5"
              >
                <button
                  type="button"
                  role="tab"
                  aria-selected={targetKind === "TRACKED_BRANCH"}
                  onClick={() => switchTargetKind("TRACKED_BRANCH")}
                  className={`rounded-[3px] px-3 py-1 text-xs font-medium transition-colors ${
                    targetKind === "TRACKED_BRANCH"
                      ? "bg-[var(--bg-surface)] font-semibold text-[var(--text-primary)]"
                      : "text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
                  }`}
                >
                  Tracked Branch
                </button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={targetKind === "PR"}
                  onClick={() => switchTargetKind("PR")}
                  className={`rounded-[3px] px-3 py-1 text-xs font-medium transition-colors ${
                    targetKind === "PR"
                      ? "bg-[var(--bg-surface)] font-semibold text-[var(--text-primary)]"
                      : "text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
                  }`}
                >
                  Pull Request
                </button>
              </div>
              {repositoryLabel ? <Lozenge tone="neutral">{repositoryLabel}</Lozenge> : null}
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <Label htmlFor="draft-target-ref" className="text-xs whitespace-nowrap">
                {targetKind === "TRACKED_BRANCH" ? "Branch Reference" : "Pull Request Number"}
              </Label>
              <Input
                id="draft-target-ref"
                placeholder={targetKind === "TRACKED_BRANCH" ? "refs/heads/main" : "42"}
                className="h-8 w-56 font-mono text-xs"
                {...targetRefRegistration}
              />
            </div>
          </div>

          {form.formState.errors.targetRef ? (
            <p className="text-xs text-[var(--danger-text)]">
              {form.formState.errors.targetRef.message}
            </p>
          ) : null}

          {hasRepoBrowser ? (
            <div className="overflow-hidden rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)]">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--border-hairline)] bg-[var(--bg-subtle)] px-3 py-1.5">
                <div className="flex items-center gap-1.5 text-xs font-semibold text-[var(--text-primary)]">
                  {targetKind === "PR" ? (
                    <GitPullRequest className="h-3.5 w-3.5 text-[var(--accent-primary)]" aria-hidden="true" />
                  ) : (
                    <GitCommitHorizontal className="h-3.5 w-3.5 text-[var(--accent-primary)]" aria-hidden="true" />
                  )}
                  <span>
                    {targetKind === "PR" ? "Open Pull Requests" : "Recent Commits"}
                  </span>
                </div>
                <span className="text-[11px] text-[var(--text-muted)]">
                  {targetKind === "PR"
                    ? "Select a pull request to inspect changed files"
                    : "Select a commit to inspect changed files"}
                </span>
              </div>

              {targetKind === "TRACKED_BRANCH" ? (
                commitsQuery.isLoading ? (
                  <div className="px-3 py-3 text-xs text-[var(--text-muted)]">
                    Loading commits...
                  </div>
                ) : commitsQuery.isError ? (
                  <div className="px-3 py-2.5 text-xs text-[var(--text-muted)]">
                    Commit history could not be loaded right now. Enter a branch ref and optional commit SHA manually.
                  </div>
                ) : (commitsQuery.data?.items.length ?? 0) === 0 ? (
                  <div className="px-3 py-3 text-xs text-[var(--text-muted)]">
                    No commits returned for this branch reference.
                  </div>
                ) : (
                  <ul
                    aria-label="Available commits"
                    className="max-h-40 divide-y divide-[var(--border-hairline)] overflow-y-auto"
                  >
                    {commitsQuery.data?.items.map((commit, index) => {
                      const selected = commit.sha === selectedCommitSha;
                      return (
                        <li key={commit.sha}>
                          <button
                            type="button"
                            onClick={() => handleSelectCommit(commit.sha)}
                            className={`flex w-full items-center justify-between gap-3 px-3 py-2 text-left text-xs transition-colors ${
                              selected ? "bg-[var(--bg-selected)]" : "hover:bg-[var(--bg-subtle)]"
                            }`}
                          >
                            <div className="flex min-w-0 items-center gap-2">
                              <Lozenge mono tone={selected ? "accent" : "neutral"}>
                                {commit.shortSha}
                              </Lozenge>
                              {index === 0 ? <Lozenge tone="success">HEAD</Lozenge> : null}
                              <span className="truncate font-medium text-[var(--text-primary)]">
                                {commit.messageHeadline}
                              </span>
                            </div>
                            <span className="shrink-0 text-[11px] text-[var(--text-muted)]">
                              {commit.authorLogin ?? commit.authorName ?? formatDateTime(commit.committedAt)}
                            </span>
                          </button>
                        </li>
                      );
                    })}
                  </ul>
                )
              ) : prsQuery.isLoading ? (
                <div className="px-3 py-3 text-xs text-[var(--text-muted)]">
                  Loading pull requests...
                </div>
              ) : prsQuery.isError ? (
                <div className="px-3 py-2.5 text-xs text-[var(--text-muted)]">
                  Pull requests could not be loaded right now. Enter the PR number manually.
                </div>
              ) : (prsQuery.data?.items.length ?? 0) === 0 ? (
                <div className="px-3 py-3 text-xs text-[var(--text-muted)]">
                  No open pull requests found in this repository.
                </div>
              ) : (
                <ul
                  aria-label="Available pull requests"
                  className="max-h-40 divide-y divide-[var(--border-hairline)] overflow-y-auto"
                >
                  {prsQuery.data?.items.map((pr) => {
                    const selected = pr.number === selectedPrNumber;
                    return (
                      <li key={pr.number}>
                        <button
                          type="button"
                          onClick={() => handleSelectPr(pr.number, pr.headSha)}
                          className={`flex w-full items-center justify-between gap-3 px-3 py-2 text-left text-xs transition-colors ${
                            selected ? "bg-[var(--bg-selected)]" : "hover:bg-[var(--bg-subtle)]"
                          }`}
                        >
                          <div className="flex min-w-0 items-center gap-2">
                            <Lozenge mono tone={selected ? "accent" : "neutral"}>
                              #{pr.number}
                            </Lozenge>
                            <span className="truncate font-medium text-[var(--text-primary)]">
                              {pr.title}
                            </span>
                          </div>
                          <span className="shrink-0 font-mono-meta text-[11px] text-[var(--text-muted)]">
                            {pr.headRef} · {shortId(pr.headSha)}
                          </span>
                        </button>
                      </li>
                    );
                  })}
                </ul>
              )}
            </div>
          ) : null}
        </div>

        {/* 2-Pane Authoring Workbench: Left = Changed Files + Code Diff, Right = Form + Selected Source Files */}
        <div
          className={
            hasRepoBrowser
              ? "grid items-start gap-4 lg:grid-cols-[minmax(0,1.05fr)_minmax(0,1fr)]"
              : "space-y-4"
          }
        >
          {hasRepoBrowser ? (
            <div className="space-y-3">
              {isViewingHistoricalCommit ? (
                <Alert variant="info">
                  Viewing historical commit {shortId(selectedCommitSha)} for reference. Draft creation remains anchored to branch HEAD ({shortId(headCommitSha)}).
                </Alert>
              ) : null}

              {(targetKind === "TRACKED_BRANCH" && commitDetailQuery.isLoading) ||
              (targetKind === "PR" && prDetailQuery.isLoading) ? (
                <div className="rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-4 text-xs text-[var(--text-muted)]">
                  Loading changed files &amp; diff...
                </div>
              ) : (targetKind === "TRACKED_BRANCH" && commitDetailQuery.isError) ||
                (targetKind === "PR" && prDetailQuery.isError) ? (
                <div className="rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-3 text-xs text-[var(--text-muted)]">
                  Changed files preview is unavailable for this selection. You can still submit the draft.
                </div>
              ) : (
                <SourceFilesDiffPanel
                  heading={
                    targetKind === "PR" && selectedPrNumber !== null
                      ? `Changed Files in PR #${selectedPrNumber}`
                      : selectedCommitSha
                        ? `Changed Files in ${shortId(selectedCommitSha)}`
                        : "Changed Files"
                  }
                  subheading="Tick files to attach as verified source evidence for this draft"
                  files={activeDiffFiles}
                  totalFiles={activeDiffTotal}
                  filesTruncated={activeDiffTruncated}
                  activePath={activeDiffPath}
                  onSelectPath={setActiveDiffPath}
                  selectedLinkPaths={selectedPathSet}
                  onToggleLinkPath={toggleSourceFileLink}
                />
              )}
            </div>
          ) : null}

          <div className="space-y-4 rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-4">
            <div className="grid gap-3 sm:grid-cols-2">
              <div className="space-y-1.5">
                <Label htmlFor="draft-relationship">Source Relationship</Label>
                <Select id="draft-relationship" {...form.register("sourceRelationship")}>
                  <option value="CODE_RELATED">Code-related change</option>
                  <option value="INDEPENDENT">Repository context</option>
                </Select>
              </div>

              <div className="space-y-1.5">
                <Label htmlFor="draft-format">Content Format</Label>
                <Select id="draft-format" {...form.register("contentFormat")}>
                  <option value="MARKDOWN">Markdown</option>
                  <option value="TEXT">Plain text</option>
                </Select>
              </div>
            </div>

            <div className="space-y-1.5">
              <Label htmlFor="draft-explicit-sha">
                {isShaReadOnly ? "Pinned Commit SHA" : "Commit SHA (optional)"}
              </Label>
              <Input
                id="draft-explicit-sha"
                readOnly={isShaReadOnly}
                placeholder="Optional 40-character hexadecimal SHA"
                className="font-mono text-xs"
                {...form.register("explicitSha")}
              />
              {form.formState.errors.explicitSha ? (
                <p className="text-xs text-[var(--danger-text)]">
                  {form.formState.errors.explicitSha.message}
                </p>
              ) : null}
            </div>

            <div className="space-y-1.5">
              <div className="flex items-center justify-between">
                <Label htmlFor="draft-initial-content">Draft Content</Label>
                <span className="font-mono-meta text-[11px] text-[var(--text-muted)]">
                  {byteCount.toLocaleString()} / {MAX_DRAFT_CONTENT_BYTES.toLocaleString()} bytes
                </span>
              </div>
              <Textarea
                id="draft-initial-content"
                rows={hasRepoBrowser ? 11 : 8}
                className="font-mono text-xs leading-relaxed"
                {...form.register("content")}
              />
              {form.formState.errors.content ? (
                <p className="text-xs text-[var(--danger-text)]">
                  {form.formState.errors.content.message}
                </p>
              ) : null}
            </div>

            {hasRepoBrowser ? (
              <div className="space-y-2 rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-canvas)] p-3">
                <div className="flex items-center justify-between gap-2">
                  <span className="text-xs font-semibold text-[var(--text-primary)]">
                    Selected Source Files ({selectedLinks.length})
                  </span>
                  <span className="text-[11px] text-[var(--text-muted)]">
                    Verified at pinned commit on creation
                  </span>
                </div>
                {linkLimitNotice ? (
                  <Alert variant="info">{linkLimitNotice}</Alert>
                ) : null}
                {selectedLinks.length === 0 ? (
                  <p className="text-xs text-[var(--text-muted)]">
                    Tick files on the left diff panel to verify and attach file-level source evidence, or create the draft with commit evidence only.
                  </p>
                ) : (
                  <ul className="space-y-1.5">
                    {selectedLinks.map((link) => (
                      <li
                        key={link.sourcePath}
                        className="flex flex-wrap items-center gap-2 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] px-2.5 py-1.5"
                      >
                        <span className="font-mono-meta min-w-0 flex-1 truncate text-[11px] text-[var(--text-primary)]">
                          {link.sourcePath}
                        </span>
                        <Input
                          aria-label={`Symbol for ${link.sourcePath}`}
                          placeholder="Symbol (optional)"
                          value={link.symbol}
                          maxLength={255}
                          onChange={(e) => updateLinkSymbol(link.sourcePath, e.target.value)}
                          className="h-7 w-40 font-mono text-[11px]"
                        />
                        <button
                          type="button"
                          aria-label={`Remove ${link.sourcePath}`}
                          onClick={() => removeSelectedLink(link.sourcePath)}
                          className="inline-flex h-6 w-6 items-center justify-center rounded-[4px] text-[var(--text-muted)] hover:bg-[var(--bg-subtle)] hover:text-[var(--text-primary)]"
                        >
                          <X className="h-3.5 w-3.5" aria-hidden="true" />
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
              </div>
            ) : null}
          </div>
        </div>
      </form>
    </Dialog>
  );
}
