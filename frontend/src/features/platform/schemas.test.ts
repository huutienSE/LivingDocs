import { describe, expect, it } from "vitest";
import { provisioningDecisionSchema } from "./schemas";

const input = { decision: "APPROVE", reason: "Reviewed request", expectedVersion: 0 };
describe("provisioning decision contract", () => {
  it.each(["", "       ", "1234567", "x".repeat(501), "abc\0defgh"])("rejects invalid reasons (%s)", reason => {
    expect(provisioningDecisionSchema.safeParse({ ...input, reason }).success).toBe(false);
  });
  it.each([8, 500])("trims and accepts %i characters", length => {
    expect(provisioningDecisionSchema.parse({ ...input, reason: `  ${"x".repeat(length)}  ` }).reason).toBe("x".repeat(length));
  });
  it.each([-1, 0.5, "1", undefined])("rejects invalid expectedVersion %s", expectedVersion => {
    expect(provisioningDecisionSchema.safeParse({ ...input, expectedVersion }).success).toBe(false);
  });
  it("accepts Reject and rejects unknown fields or decisions", () => {
    expect(provisioningDecisionSchema.parse({ ...input, decision: "REJECT" }).decision).toBe("REJECT");
    expect(provisioningDecisionSchema.safeParse({ ...input, decision: "PROVISION" }).success).toBe(false);
    expect(provisioningDecisionSchema.safeParse({ ...input, tenantId: "invented" }).success).toBe(false);
  });
});
