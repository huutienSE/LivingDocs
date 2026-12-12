import { z } from "zod";

/**
 * Computes UTF-8 byte length for password hashing limit enforcement.
 */
export function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).length;
}

const normalizedEmailSchema = z
  .string()
  .trim()
  .min(1, "Email is required.")
  .max(320, "Email must be 320 characters or fewer.")
  .email("Enter a valid email address.");

export const loginSchema = z.object({
  email: normalizedEmailSchema,
  password: z.string().min(1, "Password is required."),
});

export type LoginFormValues = z.infer<typeof loginSchema>;

export const registerSchema = z.object({
  email: normalizedEmailSchema,
  password: z
    .string()
    .min(12, "Password must be at least 12 characters.")
    .max(64, "Password must be 64 characters or fewer.")
    .refine(
      (value) => utf8ByteLength(value) <= 72,
      "Password exceeds the maximum allowed byte length.",
    ),
});

export type RegisterFormValues = z.infer<typeof registerSchema>;
