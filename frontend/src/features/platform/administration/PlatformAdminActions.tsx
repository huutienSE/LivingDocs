import { useId, useRef, useState } from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useForm } from "react-hook-form";
import { z } from "zod";
import { describeError, toApiProblem } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import { usePlatformAdminKey } from "./PlatformAdminContent";

interface Action {
  label: string;
  apply: (reason: string) => Promise<unknown>;
}

const reasonMessage = "Enter a reason between 8 and 500 characters.";
const confirmationSchema = z.object({
  reason: z.string().trim().min(8, reasonMessage).max(500, reasonMessage)
    .refine((value) => !value.includes("\0"), reasonMessage),
});

const conflictMessages: Record<string, string> = {
  STALE_VERSION: "This record changed. Review the latest details and confirm again.",
  LAST_ELIGIBLE_TENANT_OWNER: "This account is the last eligible organization owner. Assign another owner first.",
  LAST_EFFECTIVE_PLATFORM_ADMIN: "This is the last effective Platform Admin. Assign another administrator first.",
  PLATFORM_SELF_ACTION_FORBIDDEN: "You cannot perform this action on your own account.",
  PLATFORM_TARGET_INELIGIBLE: "This account is ineligible for the requested change.",
  PLATFORM_ADMIN_REVOCATION_REQUIRED: "Revoke Platform Admin access before disabling this account.",
};

export function PlatformAdminActions({ actions, target }: { actions: Action[]; target: string }) {
  const { refreshAccessContext } = useAuth();
  const queryClient = useQueryClient();
  const key = usePlatformAdminKey();
  const reasonId = useId();
  const actionPanel = useRef<HTMLDivElement>(null);
  const submitting = useRef(false);
  const [action, setAction] = useState<Action | null>(null);
  const [notice, setNotice] = useState<{ variant: "success" | "danger"; message: string }>();
  const { register, handleSubmit, reset, formState: { errors } } = useForm<z.infer<typeof confirmationSchema>>({
    resolver: zodResolver(confirmationSchema),
    defaultValues: { reason: "" },
  });
  const confirmedAction = actions.some(({ label }) => label === action?.label) ? action : null;
  const mutation = useMutation({
    mutationFn: async ({ action, reason }: { action: Action; reason: string }) => {
      try {
        await action.apply(reason);
        setNotice({ variant: "success", message: "Change saved." });
      } catch (error) {
        const problem = toApiProblem(error);
        const uncertain = problem.status === 0 || problem.status >= 500;
        setNotice({
          variant: "danger",
          message: uncertain ? "The result could not be confirmed. Review the latest details before trying again."
            : conflictMessages[problem.code] ?? describeError(problem),
        });
        if (problem.status === 403) await refreshAccessContext().catch(() => undefined);
      } finally {
        await queryClient.invalidateQueries({ queryKey: key });
      }
    },
    onSettled: () => {
      submitting.current = false;
      setAction(null);
      requestAnimationFrame(() => actionPanel.current?.focus());
    },
  });

  const submit = handleSubmit(({ reason }) => {
    if (!confirmedAction || submitting.current) return;
    submitting.current = true;
    setNotice(undefined);
    mutation.mutate({ action: confirmedAction, reason });
  });

  return <div ref={actionPanel} tabIndex={-1} className="space-y-3">
    {notice && <Alert variant={notice.variant}>{notice.message}</Alert>}
    {confirmedAction ? <form onSubmit={submit} className="space-y-3 rounded-[6px] border border-[var(--accent-border)] bg-[var(--accent-tint)] p-3">
      <p className="font-semibold">{confirmedAction.label}</p>
      <p className="break-words text-[13px]">{target}</p>
      <Label htmlFor={reasonId}>Reason</Label>
      <Textarea id={reasonId} {...register("reason")} rows={3} maxLength={500} autoFocus
        disabled={mutation.isPending} aria-invalid={Boolean(errors.reason)}
        aria-describedby={errors.reason ? `${reasonId}-error` : undefined} />
      {errors.reason && <p id={`${reasonId}-error`} role="alert" className="text-[var(--danger-text)]">{errors.reason.message}</p>}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" variant="primary" disabled={mutation.isPending}>{mutation.isPending ? "Saving..." : "Confirm change"}</Button>
        <Button type="button" disabled={mutation.isPending} onClick={() => {
          setAction(null);
          requestAnimationFrame(() => actionPanel.current?.focus());
        }}>Cancel</Button>
      </div>
    </form> : <div className="flex flex-wrap gap-2">
      {actions.map((choice) => <Button key={choice.label} disabled={mutation.isPending} onClick={() => {
        reset();
        setNotice(undefined);
        setAction(choice);
      }}>{choice.label}</Button>)}
    </div>}
  </div>;
}
