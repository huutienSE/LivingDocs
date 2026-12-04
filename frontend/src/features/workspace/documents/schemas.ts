import { z } from "zod";
import { utf8ByteLength, UUID_REGEX } from "@/lib/format";

export const MAX_DOCUMENT_TITLE_CODE_POINTS = 500;
export const MAX_DRAFT_CONTENT_BYTES = 256 * 1024;
export const SHA_40_REGEX = /^[0-9a-fA-F]{40}$/;

function hasDisallowedControlChars(value: string): boolean {
  for (const ch of value) {
    const cp = ch.codePointAt(0) ?? 0;
    if (
      cp === 0x0d ||
      cp === 0x0a ||
      cp === 0x09 ||
      cp === 0x2028 ||
      cp === 0x2029 ||
      cp < 0x20 ||
      (cp >= 0x7f && cp <= 0x9f)
    ) {
      return true;
    }
  }
  return false;
}

export function isValidTargetRef(targetKind: "TRACKED_BRANCH" | "PR", ref: string): boolean {
  if (!ref || ref.length > 255) {
    return false;
  }
  if (targetKind === "PR") {
    if (!/^[1-9][0-9]{0,9}$/.test(ref)) {
      return false;
    }
    return Number(ref) <= 2_147_483_647;
  }
  if (!ref.startsWith("refs/heads/") || ref.includes("..") || ref.includes("@{") || ref.endsWith(".")) {
    return false;
  }
  for (const ch of ref) {
    const cp = ch.codePointAt(0) ?? 0;
    if (cp <= 32 || cp === 127 || "~^:?*[\\".includes(ch)) {
      return false;
    }
  }
  return ref
    .split("/")
    .every((part) => part.length > 0 && !part.startsWith(".") && !part.endsWith(".lock"));
}

export function validateDraftContentText(content: string, ctx: z.RefinementCtx): void {
  if (!content || content.trim().length === 0) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Content cannot be empty.",
    });
    return;
  }
  if (content.includes("\0")) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Content cannot contain null characters.",
    });
    return;
  }
  if (utf8ByteLength(content) > MAX_DRAFT_CONTENT_BYTES) {
    ctx.addIssue({
      code: z.ZodIssueCode.custom,
      message: "Content cannot exceed 262,144 UTF-8 bytes.",
    });
  }
}

export const openDocumentSchema = z.object({
  documentId: z.string().trim().regex(UUID_REGEX, "Enter a valid Document ID."),
});

export const createDocumentSchema = z.object({
  title: z
    .string()
    .refine((val) => !hasDisallowedControlChars(val), {
      message: "Title must be a single line without line breaks or tabs.",
    })
    .transform((val) => val.trim())
    .refine(
      (val) => {
        const len = [...val].length;
        return len >= 1 && len <= MAX_DOCUMENT_TITLE_CODE_POINTS;
      },
      {
        message: "Title must be between 1 and 500 characters.",
      },
    ),
  collectionId: z.string().trim().regex(UUID_REGEX, "Enter a valid Collection ID."),
  repositoryConnectionId: z
    .string()
    .trim()
    .regex(UUID_REGEX, "Enter a valid Repository Connection ID."),
});

export const createDraftSchema = z
  .object({
    content: z.string(),
    contentFormat: z.enum(["MARKDOWN", "TEXT"]),
    targetKind: z.enum(["TRACKED_BRANCH", "PR"]),
    targetRef: z.string().trim().min(1, "Target reference is required.").max(255),
    explicitSha: z.string().trim().optional(),
    sourceRelationship: z.enum(["CODE_RELATED", "INDEPENDENT"]),
  })
  .superRefine((values, ctx) => {
    validateDraftContentText(values.content, ctx);

    if (!isValidTargetRef(values.targetKind, values.targetRef)) {
      ctx.addIssue({
        code: z.ZodIssueCode.custom,
        path: ["targetRef"],
        message:
          values.targetKind === "TRACKED_BRANCH"
            ? "Use a full branch reference such as refs/heads/main."
            : "Enter a positive pull request number.",
      });
    }

    if (values.explicitSha && values.explicitSha.length > 0) {
      if (!SHA_40_REGEX.test(values.explicitSha) || /^0{40}$/.test(values.explicitSha)) {
        ctx.addIssue({
          code: z.ZodIssueCode.custom,
          path: ["explicitSha"],
          message: "Commit SHA must be a non-zero 40-character hex value.",
        });
      }
    }
  });

export const editDraftContentSchema = z.object({
  content: z.string().superRefine(validateDraftContentText),
});

export const submitForReviewSchema = z.object({
  note: z
    .string()
    .max(2000, "Submission note cannot exceed 2,000 characters.")
    .optional(),
});

export type OpenDocumentFormValues = z.infer<typeof openDocumentSchema>;
export type CreateDocumentFormValues = z.infer<typeof createDocumentSchema>;
export type CreateDraftFormValues = z.infer<typeof createDraftSchema>;
export type EditDraftContentFormValues = z.infer<typeof editDraftContentSchema>;
export type SubmitForReviewFormValues = z.infer<typeof submitForReviewSchema>;
