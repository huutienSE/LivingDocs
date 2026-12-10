import { describe, expect, it } from "vitest";
import { formatStatusLabel, statusTone } from "./format";

describe("provisioning status presentation", () => {
  it.each([
    ["APPROVED", "Approved", "success"],
    ["PROVISIONED", "Provisioned", "success"],
    ["INVALIDATED", "Invalidated", "danger"],
  ])("formats %s", (status, label, tone) => {
    expect(formatStatusLabel(status)).toBe(label);
    expect(statusTone(status)).toBe(tone);
  });
});
