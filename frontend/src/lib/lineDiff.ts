export interface LineDiffEntry {
  kind: "ctx" | "add" | "del";
  text: string;
  baseLineNo: number | null;
  targetLineNo: number | null;
}

export interface LineDiffResult {
  lines: LineDiffEntry[];
  additions: number;
  deletions: number;
  truncated: boolean;
}

export interface PatchLine {
  kind: "hunk" | "add" | "del" | "ctx";
  text: string;
}

export interface ParsedFileEvidenceRef {
  repositoryConnectionId?: string;
  commitSha?: string;
  path?: string;
  blobSha?: string;
  symbol?: string;
}

const MAX_LCS_CELLS = 250_000;

function splitLines(text: string): string[] {
  if (!text) {
    return [];
  }
  return text.replace(/\r\n/g, "\n").split("\n");
}

/**
 * Computes a deterministic line-by-line diff between two document versions using LCS
 * within a bounded cell matrix, falling back to a linear replacement summary when oversized.
 */
export function computeLineDiff(baseText: string, targetText: string): LineDiffResult {
  const base = splitLines(baseText);
  const target = splitLines(targetText);
  const m = base.length;
  const n = target.length;

  if (m === 0 && n === 0) {
    return { lines: [], additions: 0, deletions: 0, truncated: false };
  }

  if (m * n > MAX_LCS_CELLS) {
    const lines: LineDiffEntry[] = [
      ...base.map((text, idx) => ({
        kind: "del" as const,
        text,
        baseLineNo: idx + 1,
        targetLineNo: null,
      })),
      ...target.map((text, idx) => ({
        kind: "add" as const,
        text,
        baseLineNo: null,
        targetLineNo: idx + 1,
      })),
    ];
    return { lines, additions: n, deletions: m, truncated: true };
  }

  const width = n + 1;
  const dp = new Int32Array((m + 1) * width);
  for (let i = m - 1; i >= 0; i -= 1) {
    const row = i * width;
    const nextRow = (i + 1) * width;
    for (let j = n - 1; j >= 0; j -= 1) {
      dp[row + j] =
        base[i] === target[j]
          ? dp[nextRow + j + 1] + 1
          : Math.max(dp[nextRow + j], dp[row + j + 1]);
    }
  }

  const lines: LineDiffEntry[] = [];
  let i = 0;
  let j = 0;
  let additions = 0;
  let deletions = 0;

  while (i < m && j < n) {
    if (base[i] === target[j]) {
      lines.push({ kind: "ctx", text: base[i], baseLineNo: i + 1, targetLineNo: j + 1 });
      i += 1;
      j += 1;
    } else if (dp[(i + 1) * width + j] >= dp[i * width + (j + 1)]) {
      lines.push({ kind: "del", text: base[i], baseLineNo: i + 1, targetLineNo: null });
      deletions += 1;
      i += 1;
    } else {
      lines.push({ kind: "add", text: target[j], baseLineNo: null, targetLineNo: j + 1 });
      additions += 1;
      j += 1;
    }
  }

  while (i < m) {
    lines.push({ kind: "del", text: base[i], baseLineNo: i + 1, targetLineNo: null });
    deletions += 1;
    i += 1;
  }

  while (j < n) {
    lines.push({ kind: "add", text: target[j], baseLineNo: null, targetLineNo: j + 1 });
    additions += 1;
    j += 1;
  }

  return { lines, additions, deletions, truncated: false };
}

/**
 * Splits a git unified patch snippet into typed lines for rendering.
 */
export function parseUnifiedPatch(patch: string | null | undefined): PatchLine[] {
  if (!patch) {
    return [];
  }
  return patch.replace(/\r\n/g, "\n").split("\n").map((line) => {
    if (line.startsWith("@@")) {
      return { kind: "hunk", text: line };
    }
    if (line.startsWith("+")) {
      return { kind: "add", text: line };
    }
    if (line.startsWith("-")) {
      return { kind: "del", text: line };
    }
    return { kind: "ctx", text: line };
  });
}

function safeDecode(value: string): string {
  try {
    return decodeURIComponent(value.replace(/\+/g, "%20"));
  } catch {
    return value;
  }
}

const FILE_EVIDENCE_URN_RE =
  /^urn:livingdocs:s04:repository-connection:([^:]+):commit:([0-9a-fA-F]{40}):path:([^:]+):blob:([0-9a-fA-F]{40})(?::symbol:(.+))?$/;

/**
 * Extracts verified commit/path/blob/symbol attributes from an S04 MANUAL_DRAFT_SOURCE_FILE URN.
 */
export function parseFileEvidenceRef(sourceRef: string | null | undefined): ParsedFileEvidenceRef | null {
  if (!sourceRef) {
    return null;
  }
  const match = FILE_EVIDENCE_URN_RE.exec(sourceRef);
  if (!match) {
    return null;
  }
  return {
    repositoryConnectionId: match[1],
    commitSha: match[2],
    path: safeDecode(match[3]),
    blobSha: match[4],
    symbol: match[5] ? safeDecode(match[5]) : undefined,
  };
}
