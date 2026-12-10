import { z } from "zod";

export const provisioningDecisionSchema = z.object({
  decision: z.enum(["APPROVE", "REJECT"]),
  reason: z.string().trim()
    .min(8, "Enter a reason between 8 and 500 characters.")
    .max(500, "Enter a reason between 8 and 500 characters.")
    .refine(value => !value.includes("\0"), "Remove invalid characters from the reason."),
  expectedVersion: z.number().int().nonnegative(),
}).strict();

export type ProvisioningDecisionValues = z.infer<typeof provisioningDecisionSchema>;
