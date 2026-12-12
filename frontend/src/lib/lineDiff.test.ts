import { describe, expect, it } from "vitest";
import { computeLineDiff, parseFileEvidenceRef, parseUnifiedPatch } from "@/lib/lineDiff";

describe("lineDiff utilities", () => {
  it("computes context, deleted, and added lines with accurate counts", () => {
    const base = [
      "# Payments API",
      "- POST /v1/refunds issues a refund.",
      "Keep existing auth header.",
    ].join("\n");
    const target = [
      "# Payments API",
      "- POST /v2/refunds requires X-Request-Key.",
      "Keep existing auth header.",
      "Returns 409 Conflict on overrun.",
    ].join("\n");

    const diff = computeLineDiff(base, target);

    expect(diff.truncated).toBe(false);
    expect(diff.additions).toBe(2);
    expect(diff.deletions).toBe(1);
    expect(diff.lines).toEqual([
      { kind: "ctx", text: "# Payments API", baseLineNo: 1, targetLineNo: 1 },
      { kind: "del", text: "- POST /v1/refunds issues a refund.", baseLineNo: 2, targetLineNo: null },
      { kind: "add", text: "- POST /v2/refunds requires X-Request-Key.", baseLineNo: null, targetLineNo: 2 },
      { kind: "ctx", text: "Keep existing auth header.", baseLineNo: 3, targetLineNo: 3 },
      { kind: "add", text: "Returns 409 Conflict on overrun.", baseLineNo: null, targetLineNo: 4 },
    ]);
  });

  it("parses unified git patches into typed diff lines", () => {
    const parsed = parseUnifiedPatch(
      "@@ -42,3 +42,4 @@ public class RefundController {\n   keep();\n-  oldCall();\n+  newCall();",
    );

    expect(parsed).toEqual([
      { kind: "hunk", text: "@@ -42,3 +42,4 @@ public class RefundController {" },
      { kind: "ctx", text: "   keep();" },
      { kind: "del", text: "-  oldCall();" },
      { kind: "add", text: "+  newCall();" },
    ]);
    expect(parseUnifiedPatch(null)).toEqual([]);
  });

  it("parses S04 MANUAL_DRAFT_SOURCE_FILE URNs with and without symbols", () => {
    const sha = "a".repeat(40);
    const blob = "b".repeat(40);
    const withSymbol = parseFileEvidenceRef(
      `urn:livingdocs:s04:repository-connection:55555555-5555-4555-8555-555555555555:commit:${sha}:path:src%2Fmain%2FRefundController.java:blob:${blob}:symbol:createRefund`,
    );
    expect(withSymbol).toEqual({
      repositoryConnectionId: "55555555-5555-4555-8555-555555555555",
      commitSha: sha,
      path: "src/main/RefundController.java",
      blobSha: blob,
      symbol: "createRefund",
    });

    const withoutSymbol = parseFileEvidenceRef(
      `urn:livingdocs:s04:repository-connection:55555555-5555-4555-8555-555555555555:commit:${sha}:path:README.md:blob:${blob}`,
    );
    expect(withoutSymbol).toEqual({
      repositoryConnectionId: "55555555-5555-4555-8555-555555555555",
      commitSha: sha,
      path: "README.md",
      blobSha: blob,
      symbol: undefined,
    });

    const withEncodedSpacesAndPlus = parseFileEvidenceRef(
      `urn:livingdocs:s04:repository-connection:55555555-5555-4555-8555-555555555555:commit:${sha}:path:docs%2Fapi+v2%2Bnotes.md:blob:${blob}:symbol:handle+refund`,
    );
    expect(withEncodedSpacesAndPlus).toEqual({
      repositoryConnectionId: "55555555-5555-4555-8555-555555555555",
      commitSha: sha,
      path: "docs/api v2+notes.md",
      blobSha: blob,
      symbol: "handle refund",
    });

    expect(parseFileEvidenceRef("refs/heads/main")).toBeNull();
  });
});
