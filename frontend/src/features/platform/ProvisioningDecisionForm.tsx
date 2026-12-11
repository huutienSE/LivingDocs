import { useEffect, useRef, useState } from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation } from "@tanstack/react-query";
import { useForm } from "react-hook-form";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { describeError, toApiProblem } from "@/api/client/problem";
import {
  decidePlatformProvisioningRequest,
  type DecisionView, type PlatformProvisioningItem,
} from "@/api/platformProvisioningApi";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Textarea } from "@/components/ui/textarea";
import { provisioningDecisionSchema, type ProvisioningDecisionValues } from "./schemas";

interface Props {
  item: PlatformProvisioningItem;
  canDecide: boolean;
  disabled?: boolean;
  onLockChange: (locked: boolean) => void;
  onReload: () => Promise<boolean>;
  onPermissionDenied: () => Promise<void>;
  onSuccess: (result: DecisionView) => Promise<void>;
}

type Recovery = "none" | "uncertain" | "review" | "ineligible" | "blocked" | "closed" | "denied";

export function ProvisioningDecisionForm({ item, canDecide, disabled = false, onLockChange, onReload, onPermissionDenied, onSuccess }: Props) {
  const [recovery, setRecovery] = useState<Recovery>("none");
  const [error, setError] = useState("");
  const [reviewReady, setReviewReady] = useState(false);
  const [reloading, setReloading] = useState(false);
  const attempt = useRef<{ key: string; values: ProvisioningDecisionValues } | null>(null);
  const sending = useRef(false);
  const observedVersion = useRef(item.version);
  const form = useForm<ProvisioningDecisionValues>({
    resolver: zodResolver(provisioningDecisionSchema),
    defaultValues: { decision: "APPROVE", reason: "", expectedVersion: item.version },
  });
  const action = form.watch("decision");
  const reason = form.watch("reason");

  async function reload() {
    setReloading(true);
    try { return await onReload(); }
    catch { return false; }
    finally { setReloading(false); }
  }

  const mutation = useMutation({
    retry: false,
    mutationFn: (values: ProvisioningDecisionValues) => {
      // An ambiguous result must replay the exact original intent, including its version.
      if (recovery !== "uncertain" || !attempt.current) {
        attempt.current = { key: createIdempotencyKey(), values };
      }
      const intent = attempt.current;
      return decidePlatformProvisioningRequest(item.requestId, intent.values.decision,
        intent.values.reason, intent.values.expectedVersion, intent.key);
    },
    onSuccess: async (result) => {
      attempt.current = null;
      setRecovery("closed");
      setError("");
      await onSuccess(result);
    },
    onError: async (failure) => {
      const problem = toApiProblem(failure);
      setError(describeError(problem));
      if (problem.status === 0 || problem.status >= 500) {
        setRecovery("uncertain");
        return;
      }
      if (problem.status === 403) {
        setRecovery("denied");
        await onPermissionDenied();
        return;
      }
      if (problem.status === 401) { setRecovery("denied"); return; }
      if (problem.status === 404 || problem.code === "PROVISIONING_REQUEST_ALREADY_DECIDED") {
        setRecovery("closed");
        await reload();
        return;
      }
      if (problem.code === "PROVISIONING_REQUEST_VERSION_CONFLICT") {
        attempt.current = null;
        setRecovery("review");
        setReviewReady(await reload());
        return;
      }
      if (problem.code === "PROVISIONING_REQUESTER_INELIGIBLE") {
        attempt.current = null;
        setRecovery("ineligible");
        await reload();
        return;
      }
      if (problem.status === 409) {
        // A key conflict is not permission to generate another key and resubmit blindly.
        setRecovery("blocked");
        await reload();
        return;
      }
      attempt.current = null;
    },
    onSettled: () => { sending.current = false; },
  });
  const locked = mutation.isPending || recovery === "uncertain";
  const denied = !canDecide || recovery === "denied";

  useEffect(() => {
    onLockChange(locked);
    return () => onLockChange(false);
  }, [locked, onLockChange]);

  useEffect(() => {
    if (observedVersion.current === item.version) return;
    observedVersion.current = item.version;
    if (recovery === "uncertain") return;
    form.setValue("expectedVersion", item.version);
    if (recovery === "none" && reason.trim()) {
      setRecovery("review");
      setReviewReady(true);
    }
  }, [item.version, form, recovery, reason]);

  if (denied) return <div className="space-y-3">
    <Alert variant={recovery === "denied" ? "danger" : "info"}>
      {recovery === "denied" ? error : "View-only access. Deciding requests requires additional permission."}
    </Alert>
    {reason && <label className="block space-y-1 text-xs">Unsent reason
      <Textarea value={reason} readOnly />
    </label>}
  </div>;

  return <div className="space-y-3">
    <h3 className="text-sm font-semibold">Review decision</h3>
    {error && <Alert variant="warning">{error}</Alert>}
    {recovery === "uncertain" && <Alert variant="warning">
      We could not confirm the result. Keep this decision unchanged and retry the same submission.
    </Alert>}
    {recovery === "review" && <Alert variant="warning">
      <p>Your reason has been kept as a draft. Review the latest details before confirming again.</p>
      <Button className="mt-2" size="sm" disabled={mutation.isPending || reloading} onClick={async () => {
        if (!reviewReady) { setReviewReady(await reload()); return; }
        form.setValue("expectedVersion", item.version);
        setRecovery("none"); setError(""); form.setFocus("reason");
      }}>{reviewReady ? "I have reviewed the latest details" : "Reload latest details"}</Button>
    </Alert>}
    {recovery === "blocked" && <Alert variant="warning">
      Check the current request status before starting another decision.
      <Button className="mt-2" size="sm" disabled={reloading} onClick={() => void reload()}>Refresh status</Button>
    </Alert>}
    {recovery !== "closed" && <form className="space-y-3" noValidate onSubmit={form.handleSubmit(values => {
      if (sending.current || disabled || !canDecide || item.status !== "PENDING" || recovery === "review" || recovery === "blocked"
          || (recovery === "ineligible" && values.decision === "APPROVE")) return;
      sending.current = true;
      setError("");
      mutation.mutate(values);
    })}>
      <div role="group" aria-label="Decision" className="flex gap-2">
        <Button className="min-h-11 flex-1 sm:min-h-8" aria-pressed={action === "APPROVE"}
          variant={action === "APPROVE" ? "primary" : "default"}
          disabled={disabled || locked || recovery === "ineligible" || recovery === "blocked"}
          onClick={() => form.setValue("decision", "APPROVE")}>Approve</Button>
        <Button className={`min-h-11 flex-1 sm:min-h-8 ${action === "REJECT" ? "bg-[var(--danger-bg)]" : ""}`} aria-pressed={action === "REJECT"} variant="dangerOutline"
          disabled={disabled || locked || recovery === "blocked"}
          onClick={() => form.setValue("decision", "REJECT")}>Reject</Button>
      </div>
      <div>
        <label htmlFor="decision-reason" className="text-xs font-semibold">Decision reason</label>
        <Textarea id="decision-reason" className="mt-1.5 min-h-[104px]" maxLength={500} readOnly={locked || recovery === "blocked"}
          aria-required="true" aria-invalid={Boolean(form.formState.errors.reason)}
          aria-describedby={`decision-help${form.formState.errors.reason ? " decision-error" : ""}`}
          placeholder="Explain the reason for your decision…" {...form.register("reason")} />
        <div id="decision-help" className="mt-1.5 flex justify-between gap-2 text-[11px] text-[var(--text-secondary)]">
          <span>8–500 characters after trimming</span><span>{reason.trim().length}/500</span>
        </div>
        {form.formState.errors.reason && <p id="decision-error" role="alert" className="mt-1 text-xs text-[var(--danger-text)]">
          {form.formState.errors.reason.message}
        </p>}
      </div>
      <p className="text-xs text-[var(--text-secondary)]">{action === "APPROVE"
        ? "Approval moves this request to Approved. Organization setup is a separate step."
        : "Rejecting closes this request. The requester can submit a new request."}</p>
      <div className="flex flex-wrap gap-2">
        <Button type="submit" className="min-h-11 sm:min-h-8" variant={action === "APPROVE" ? "primary" : "dangerOutline"}
          disabled={disabled || mutation.isPending || reloading || recovery === "review" || recovery === "blocked"
            || (recovery === "ineligible" && action === "APPROVE")}>
          {mutation.isPending ? "Submitting..." : recovery === "uncertain" ? "Retry same decision"
            : action === "APPROVE" ? "Confirm approval" : "Confirm rejection"}
        </Button>
        <Button className="min-h-11 sm:min-h-8" disabled={locked || recovery === "blocked"} onClick={() => { form.setValue("reason", ""); form.clearErrors(); form.setFocus("reason"); }}>Clear</Button>
      </div>
    </form>}
  </div>;
}
