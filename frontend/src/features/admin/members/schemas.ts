import { z } from "zod";

export const emailActionSchema = z.object({
  email: z
    .string()
    .trim()
    .min(1, "Email is required.")
    .max(320, "Email must be 320 characters or fewer.")
    .email("Enter a valid email address."),
});

export type EmailActionFormValues = z.infer<typeof emailActionSchema>;
