import { z } from "zod";

const emptyToUndefined = (value: unknown) => (value === "" || value === null ? undefined : value);

/** Filters of the drift issue list; empty select values are dropped so they are never sent as query params. */
export const driftFilterSchema = z.object({
  state: z.preprocess(
    emptyToUndefined,
    z.enum(["DETECTED", "ANALYZED", "SUGGESTED", "RESOLVED", "DISMISSED"]).optional(),
  ),
  severity: z.preprocess(emptyToUndefined, z.enum(["LOW", "MEDIUM", "HIGH", "CRITICAL"]).optional()),
  targetKind: z.preprocess(emptyToUndefined, z.enum(["PULL_REQUEST", "TRACKED_BRANCH"]).optional()),
});

export type DriftFilterValues = z.infer<typeof driftFilterSchema>;
