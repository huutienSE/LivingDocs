import * as React from "react";
import type { SourceDiffFileView } from "@/api/githubIntegrationApi";
import { EmptyState } from "@/components/shared/EmptyState";
import { Lozenge } from "@/components/shared/Lozenge";
import { computeLineDiff, parseUnifiedPatch } from "@/lib/lineDiff";

function fileStatusTone(status: string): "success" | "pending" | "danger" | "neutral" {
  switch (status.toLowerCase()) {
    case "added":
      return "success";
    case "removed":
      return "danger";
    case "modified":
    case "renamed":
    case "copied":
    case "changed":
      return "pending";
    default:
      return "neutral";
  }
}

function diffRowClasses(kind: "hunk" | "add" | "del" | "ctx"): string {
  switch (kind) {
    case "add":
      return "bg-[var(--success-bg)] text-[var(--success-text)]";
    case "del":
      return "bg-[var(--danger-bg)] text-[var(--danger-text)]";
    case "hunk":
      return "bg-[var(--accent-tint)] text-[var(--accent-hover)] font-semibold";
    default:
      return "bg-[var(--bg-canvas)] text-[var(--text-secondary)]";
  }
}

export interface SourceFilesDiffPanelProps {
  heading: string;
  subheading?: string;
  files: SourceDiffFileView[];
  totalFiles?: number;
  filesTruncated?: boolean;
  activePath?: string | null;
  onSelectPath?: (path: string) => void;
  selectedLinkPaths?: Set<string>;
  onToggleLinkPath?: (file: SourceDiffFileView) => void;
  emptyTitle?: string;
  emptyDescription?: string;
}

/**
 * Displays bounded changed repository files with optional link selection and unified patch preview.
 */
export function SourceFilesDiffPanel({
  heading,
  subheading,
  files,
  totalFiles,
  filesTruncated = false,
  activePath,
  onSelectPath,
  selectedLinkPaths,
  onToggleLinkPath,
  emptyTitle = "No changed files available",
  emptyDescription = "Select a commit or pull request with changed files to inspect diffs.",
}: SourceFilesDiffPanelProps) {
  const resolvedActivePath = React.useMemo(() => {
    if (activePath && files.some((file) => file.path === activePath)) {
      return activePath;
    }
    return files[0]?.path ?? "";
  }, [activePath, files]);

  const activeFile = React.useMemo(
    () => files.find((file) => file.path === resolvedActivePath) ?? files[0] ?? null,
    [files, resolvedActivePath],
  );

  const patchLines = React.useMemo(
    () => parseUnifiedPatch(activeFile?.patch),
    [activeFile?.patch],
  );

  if (files.length === 0) {
    return (
      <div className="rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-4">
        <EmptyState title={emptyTitle} description={emptyDescription} />
      </div>
    );
  }

  const displayedTotal = totalFiles ?? files.length;

  return (
    <div className="space-y-3">
      <div className="overflow-hidden rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-surface)]">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--border-hairline)] px-3 py-2.5">
          <div>
            <div className="text-xs font-semibold text-[var(--text-primary)]">{heading}</div>
            {subheading ? (
              <div className="text-[11px] text-[var(--text-muted)]">{subheading}</div>
            ) : null}
          </div>
          <div className="flex items-center gap-1.5">
            {filesTruncated ? (
              <Lozenge tone="pending">
                Showing {files.length} of {displayedTotal}
              </Lozenge>
            ) : (
              <Lozenge tone="neutral">{files.length} file(s)</Lozenge>
            )}
            {selectedLinkPaths ? (
              <Lozenge tone="accent">{selectedLinkPaths.size} linked</Lozenge>
            ) : null}
          </div>
        </div>

        <ul className="max-h-56 divide-y divide-[var(--border-hairline)] overflow-y-auto">
          {files.map((file) => {
            const isActive = file.path === activeFile?.path;
            const isLinked = selectedLinkPaths?.has(file.path) ?? false;
            const linkable = Boolean(onToggleLinkPath) && file.status !== "removed";
            return (
              <li
                key={file.path}
                className={`flex items-center justify-between gap-2 px-3 py-2 text-xs transition-colors ${
                  isActive ? "bg-[var(--bg-selected)]" : "hover:bg-[var(--bg-subtle)]"
                }`}
              >
                <div className="flex min-w-0 flex-1 items-center gap-2">
                  {onToggleLinkPath ? (
                    <input
                      type="checkbox"
                      aria-label={`Link file ${file.path}`}
                      checked={isLinked}
                      disabled={!linkable}
                      title={
                        !linkable
                          ? "Removed files cannot be attached as existing source evidence"
                          : undefined
                      }
                      onChange={() => onToggleLinkPath(file)}
                    />
                  ) : null}
                  <button
                    type="button"
                    onClick={() => onSelectPath?.(file.path)}
                    className="flex min-w-0 flex-1 items-center gap-2 text-left"
                  >
                    <Lozenge tone={fileStatusTone(file.status)}>{file.status}</Lozenge>
                    <span className="font-mono-meta truncate text-[12px] text-[var(--text-primary)]">
                      {file.path}
                    </span>
                  </button>
                </div>
                <span className="shrink-0 font-mono-meta text-[11px]">
                  <span className="text-[var(--success-text)]">+{file.additions}</span>{" "}
                  <span className="text-[var(--danger-text)]">-{file.deletions}</span>
                </span>
              </li>
            );
          })}
        </ul>
      </div>

      {activeFile ? (
        <div className="overflow-hidden rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-surface)]">
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--border-default)] bg-[var(--bg-subtle)] px-3 py-2 text-xs">
            <div className="min-w-0">
              <span className="font-mono-meta break-all text-[var(--text-primary)]">
                {activeFile.path}
              </span>
              {activeFile.previousPath ? (
                <span className="ml-2 text-[11px] text-[var(--text-muted)]">
                  (from {activeFile.previousPath})
                </span>
              ) : null}
            </div>
            <div className="flex items-center gap-2">
              {activeFile.patchTruncated ? (
                <Lozenge tone="pending">Patch truncated</Lozenge>
              ) : null}
              <span className="font-mono-meta text-[11px] font-semibold">
                <span className="text-[var(--success-text)]">+{activeFile.additions}</span>{" "}
                <span className="text-[var(--danger-text)]">-{activeFile.deletions}</span>
              </span>
            </div>
          </div>

          {patchLines.length === 0 ? (
            <div className="bg-[var(--bg-canvas)] px-3 py-4 text-xs text-[var(--text-muted)]">
              No unified text patch returned for this file (binary, large file, or metadata-only change).
            </div>
          ) : (
            <div className="max-h-80 overflow-auto font-mono text-[12px] leading-relaxed">
              {patchLines.map((line, index) => (
                <div
                  key={`${index}:${line.kind}`}
                  className={`border-b border-[var(--border-hairline)] px-3 py-0.5 whitespace-pre-wrap break-words last:border-b-0 ${diffRowClasses(
                    line.kind,
                  )}`}
                >
                  {line.text || " "}
                </div>
              ))}
            </div>
          )}
        </div>
      ) : null}
    </div>
  );
}

export interface TextLineDiffViewProps {
  baseLabel: string;
  targetLabel: string;
  baseText: string;
  targetText: string;
}

/**
 * Renders a deterministic line diff between two documentation version text payloads.
 */
export function TextLineDiffView({
  baseLabel,
  targetLabel,
  baseText,
  targetText,
}: TextLineDiffViewProps) {
  const diff = React.useMemo(
    () => computeLineDiff(baseText, targetText),
    [baseText, targetText],
  );

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
        <span className="text-[var(--text-secondary)]">
          Comparing <strong className="text-[var(--text-primary)]">{baseLabel}</strong> &rarr;{" "}
          <strong className="text-[var(--text-primary)]">{targetLabel}</strong>
        </span>
        <div className="flex items-center gap-1.5">
          {diff.truncated ? <Lozenge tone="pending">Simplified large diff</Lozenge> : null}
          <Lozenge tone="accent">
            +{diff.additions} lines &middot; -{diff.deletions} lines
          </Lozenge>
        </div>
      </div>

      {diff.lines.length === 0 ? (
        <div className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-4 text-xs text-[var(--text-muted)]">
          Both versions have empty content.
        </div>
      ) : (
        <div className="max-h-[440px] overflow-auto rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-surface)] font-mono text-[12px] leading-relaxed">
          {diff.lines.map((entry, idx) => {
            const prefix = entry.kind === "add" ? "+" : entry.kind === "del" ? "-" : " ";
            return (
              <div
                key={`${idx}:${entry.kind}`}
                className={`border-b border-[var(--border-hairline)] px-3 py-0.5 whitespace-pre-wrap break-words last:border-b-0 ${diffRowClasses(
                  entry.kind,
                )}`}
              >
                {prefix} {entry.text}
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
