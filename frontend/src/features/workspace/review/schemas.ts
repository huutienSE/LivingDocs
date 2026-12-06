import { z } from "zod";
import { UUID_REGEX } from "@/lib/format";

export const openVersionSchema = z.object({
  versionId: z.string().trim().regex(UUID_REGEX, "Enter a valid Version ID."),
});

export const reviewCommentSchema = z.object({
  sectionRef: z
    .string()
    .max(255, "Section reference cannot exceed 255 characters.")
    .refine((val) => !val.includes("\0"), "Section reference contains invalid characters.")
    .refine(
      (val) => val.length === 0 || /\S/.test(val),
      "Section reference cannot contain only whitespace.",
    )
    .optional(),
  message: z
    .string()
    .refine((val) => !val.includes("\0"), "Comment contains invalid characters.")
    .refine((val) => val.trim().length >= 1, "Comment message is required.")
    .refine((val) => val.length <= 10_000, "Comment cannot exceed 10,000 characters."),
});

const STAFF_EDIT_DISALLOWED_CHARS = /[\r\n\t\\`*_[\]<>#|~${}\u0000-\u001f\u007f-\u009f\u2028\u2029]/;

export const staffMinorEditSchema = z
  .object({
    expectedText: z
      .string()
      .refine((val) => val.trim().length >= 1, "Enter the exact text to replace.")
      .refine((val) => val.length <= 2000, "Text to replace cannot exceed 2,000 characters."),
    replacementText: z
      .string()
      .refine((val) => val.trim().length >= 1, "Replacement text is required.")
      .refine((val) => val.length <= 2000, "Replacement text cannot exceed 2,000 characters."),
    reason: z
      .string()
      .refine((val) => !val.includes("\0"), "Reason contains invalid characters.")
      .refine((val) => val.trim().length >= 1, "Provide a brief reason for this prose edit.")
      .refine((val) => val.length <= 2000, "Reason cannot exceed 2,000 characters."),
  })
  .superRefine((values, ctx) => {
    if (STAFF_EDIT_DISALLOWED_CHARS.test(values.expectedText)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        path: ["expectedText"],
        message: "Use plain prose without line breaks or Markdown formatting characters.",
      });
    }
    if (STAFF_EDIT_DISALLOWED_CHARS.test(values.replacementText)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        path: ["replacementText"],
        message: "Use plain prose without line breaks or Markdown formatting characters.",
      });
    }
    if (values.expectedText === values.replacementText) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        path: ["replacementText"],
        message: "Replacement text must differ from the original text.",
      });
    }
  });

export const staffDecisionSchema = z
  .object({
    decision: z.enum(["PASS", "RETURN_FOR_REVISION"]),
    feedback: z.string().optional(),
  })
  .superRefine((values, ctx) => {
    if (values.decision === "RETURN_FOR_REVISION") {
      if (!values.feedback || values.feedback.trim().length === 0) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          path: ["feedback"],
          message: "Explain what needs revision before returning this draft.",
        });
      }
    }
  });

export type OpenVersionFormValues = z.infer<typeof openVersionSchema>;
export type ReviewCommentFormValues = z.infer<typeof reviewCommentSchema>;
export type StaffMinorEditFormValues = z.infer<typeof staffMinorEditSchema>;
export type StaffDecisionFormValues = z.infer<typeof staffDecisionSchema>;

/**
 * Finds the unique UTF-16 offset range of expectedText inside content for Staff Minor Edits.
 */
export function findUniqueProseRange(
  content: string,
  expectedText: string,
): { ok: true; startOffset: number; endOffset: number } | { ok: false; message: string } {
  const first = content.indexOf(expectedText);
  if (first === -1) {
    return {
      ok: false,
      message: "The exact phrase was not found in the current draft content.",
    };
  }
  const second = content.indexOf(expectedText, first + 1);
  if (second !== -1) {
    return {
      ok: false,
      message: "Multiple matches found. Include a few surrounding words so the match is unique.",
    };
  }
  return {
    ok: true,
    startOffset: first,
    endOffset: first + expectedText.length,
  };
}
