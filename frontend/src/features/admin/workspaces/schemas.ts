import { z } from "zod";
import { UUID_REGEX } from "@/lib/format";

export const createWorkspaceSchema = z.object({
  name: z
    .string()
    .trim()
    .min(1, "Workspace name is required.")
    .max(255, "Workspace name must be 255 characters or fewer."),
});

export type CreateWorkspaceFormValues = z.infer<typeof createWorkspaceSchema>;

export const addWorkspaceMemberSchema = z.object({
  tenantMembershipId: z
    .string()
    .trim()
    .regex(UUID_REGEX, "Select a member or enter a valid membership ID."),
});

export type AddWorkspaceMemberFormValues = z.infer<typeof addWorkspaceMemberSchema>;
