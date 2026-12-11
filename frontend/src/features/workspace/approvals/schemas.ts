import { z } from "zod";
import { UUID_REGEX } from "@/lib/format";

export const openApprovalVersionSchema = z.object({
  versionId: z.string().trim().regex(UUID_REGEX, "Enter a valid Version ID."),
});

export const managerDecisionSchema = z
  .object({
    decision: z.enum(["FINAL_APPROVE", "RETURN_TO_STAFF", "RETURN_TO_DEVELOPER", "REJECT"]),
    reason: z.string().optional(),
  })
  .superRefine((values, ctx) => {
    if (values.decision !== "FINAL_APPROVE" && (!values.reason || values.reason.trim().length === 0)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        path: ["reason"],
        message: "Provide a reason before returning or rejecting this version.",
      });
    }
  });

export type OpenApprovalVersionFormValues = z.infer<typeof openApprovalVersionSchema>;
export type ManagerDecisionFormValues = z.infer<typeof managerDecisionSchema>;
