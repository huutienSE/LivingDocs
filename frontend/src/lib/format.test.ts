import { describe, expect, it } from "vitest";
import { formatStatusLabel, statusTone } from "./format";

describe("provisioning status presentation", () => {
  it.each([
    ["PENDING", "Pending", "pending"],
    ["APPROVED", "Approved", "success"],
    ["REJECTED", "Rejected", "danger"],
    ["PROVISIONED", "Provisioned", "success"],
    ["INVALIDATED", "Invalidated", "danger"],
    ["FUTURE_STATUS", "Unknown", "neutral"],
  ])("labels %s without exposing raw enums", (status, label, tone) => {
    expect(formatStatusLabel(status)).toBe(label);
    expect(statusTone(status)).toBe(tone);
  });

  it("preserves labels and tones shared by existing organization screens", () => {
    expect(formatStatusLabel("ACTIVE")).toBe("Active");
    expect(statusTone("ACTIVE")).toBe("success");
    expect(formatStatusLabel("REVOKED")).toBe("Revoked");
    expect(statusTone("REVOKED")).toBe("danger");
  });
});
