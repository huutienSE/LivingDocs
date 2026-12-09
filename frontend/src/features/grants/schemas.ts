import { z } from "zod";
import { UUID_REGEX } from "@/lib/format";

export const requestGrantSchema = z.object({
  workspaceId: z.string().trim().regex(UUID_REGEX, "Select a workspace."),
  workspaceMembershipId: z
    .string()
    .trim()
    .regex(UUID_REGEX, "Select a member or enter a valid workspace membership ID."),
  repositoryConnectionId: z
    .string()
    .trim()
    .regex(UUID_REGEX, "Enter a valid repository connection ID."),
  provenance: z
    .string()
    .trim()
    .min(10, "Reason must be at least 10 characters.")
    .max(2000, "Reason must be 2000 characters or fewer."),
});

export type RequestGrantFormValues = z.infer<typeof requestGrantSchema>;
