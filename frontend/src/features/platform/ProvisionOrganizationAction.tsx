import { useEffect, useRef, useState } from "react";
import { useMutation } from "@tanstack/react-query";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { describeError, toApiProblem } from "@/api/client/problem";
import { provisionPlatformTenant, type PlatformProvisioningItem } from "@/api/platformProvisioningApi";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";

interface CreationAttempt {
  requestId: string;
  version: number;
  key: string;
}

type CreationState =
  | { kind: "ready"; message?: string }
  | { kind: "confirm"; version: number }
  | { kind: "uncertain"; attempt: CreationAttempt }
  | { kind: "reload" | "blocked"; message: string };

interface Props {
  item: PlatformProvisioningItem;
  disabled?: boolean;
  onLockChange: (locked: boolean) => void;
  onReload: () => Promise<boolean>;
  onPermissionDenied: () => Promise<void>;
  onResult: (
    status: "PROVISIONED" | "INVALIDATED", message: string, variant: "success" | "info" | "warning",
  ) => Promise<void>;
}

export function ProvisionOrganizationAction({ item, disabled, onLockChange, onReload, onPermissionDenied, onResult }: Props) {
  const [state, setState] = useState<CreationState>({ kind: "ready" });
  const [reloading, setReloading] = useState(false);
  const sending = useRef(false);
  const confirmationHeading = useRef<HTMLHeadingElement>(null);
  const createButton = useRef<HTMLButtonElement>(null);
  const restoreFocus = useRef(false);

  async function reloadLatest() {
    setReloading(true);
    try { return await onReload(); }
    catch { return false; }
    finally { setReloading(false); }
  }

  const creation = useMutation({
    retry: false,
    mutationFn: ({ requestId, version, key }: CreationAttempt) => provisionPlatformTenant(requestId, version, key),
    onSuccess: async ({ tenantName }) => {
      await onResult("PROVISIONED", `Organization “${tenantName}” was created.`, "success");
    },
    onError: async (failure, attempt) => {
      const problem = toApiProblem(failure);
      if (problem.status === 0 || problem.status >= 500) {
        setState({ kind: "uncertain", attempt });
        return;
      }
      if (problem.status === 403) {
        setState({ kind: "blocked", message: "You no longer have permission to create organizations." });
        await onPermissionDenied();
        return;
      }
      if (problem.status === 404 || problem.code === "PROVISIONING_REQUEST_NOT_APPROVED") {
        setState({ kind: "blocked", message: "This request is no longer available for organization setup." });
        await reloadLatest();
        return;
      }
      switch (problem.code) {
        case "PROVISIONING_REQUEST_APPROVAL_INVALIDATED":
          await onResult("INVALIDATED", "The requester is no longer eligible. The approval has been invalidated.", "warning");
          break;
        case "PROVISIONING_REQUEST_ALREADY_PROVISIONED":
          await onResult("PROVISIONED", "An organization was already created for this request.", "info");
          break;
        case "PROVISIONING_REQUEST_VERSION_CONFLICT": {
          const message = "This request changed. Review the latest details before confirming again.";
          setState({ kind: await reloadLatest() ? "ready" : "reload", message });
          break;
        }
        case "PROVISIONING_REQUEST_APPROVAL_UNVERIFIED":
          setState({ kind: "blocked", message: "The approval could not be verified. Contact a platform administrator for help." });
          break;
        case "IDEMPOTENCY_CONFLICT":
          setState({ kind: "blocked", message: "This creation attempt conflicts with an earlier one. Check the current request status." });
          await reloadLatest();
          break;
        default:
          setState({ kind: problem.status === 401 || problem.status === 409 ? "blocked" : "ready", message: describeError(problem) });
      }
    },
    onSettled: () => { sending.current = false; },
  });

  const locked = creation.isPending || reloading || state.kind === "uncertain";
  useEffect(() => {
    onLockChange(locked);
    return () => onLockChange(false);
  }, [locked, onLockChange]);

  useEffect(() => {
    if (state.kind === "confirm") confirmationHeading.current?.focus();
    if (state.kind === "ready" && restoreFocus.current) {
      restoreFocus.current = false;
      createButton.current?.focus();
    }
  }, [state.kind]);

  function submit() {
    if (sending.current || disabled || reloading || item.status !== "APPROVED") return;
    // A retry must keep the version and key from the original POST.
    const attempt = state.kind === "uncertain" ? state.attempt
      : state.kind === "confirm" && state.version === item.version
        ? { requestId: item.requestId, version: state.version, key: createIdempotencyKey() }
        : null;
    if (!attempt) return;
    sending.current = true;
    creation.mutate(attempt);
  }

  const busy = disabled || creation.isPending || reloading;
  const stale = state.kind === "confirm" && state.version !== item.version;

  return <div className="mt-3 space-y-3">
    {"message" in state && state.message && <Alert variant="warning">{state.message}</Alert>}
    {state.kind === "uncertain" && <Alert variant="warning">
      We could not confirm whether the organization was created. You can safely retry the same attempt.
    </Alert>}
    {state.kind === "ready" && <Button ref={createButton} className="min-h-11 sm:min-h-8" size="sm" variant="primary" disabled={busy}
      onClick={() => setState({ kind: "confirm", version: item.version })}>Create organization</Button>}
    {state.kind === "confirm" && <div className="space-y-2">
      <h3 ref={confirmationHeading} tabIndex={-1} className="text-sm font-semibold">Confirm organization creation</h3>
      <p className="break-words text-[13px]">Create <strong>{item.organizationName}</strong> and make the requester its initial owner?</p>
      {stale && <Alert variant="warning">The request changed. Review the latest details and start confirmation again.</Alert>}
      <div className="flex flex-wrap gap-2">
        <Button className="min-h-11 sm:min-h-8" size="sm" variant="primary" disabled={busy || stale} onClick={submit}>
          {creation.isPending ? "Creating organization..." : "Confirm creation"}
        </Button>
        <Button className="min-h-11 sm:min-h-8" size="sm" disabled={creation.isPending} onClick={() => {
          restoreFocus.current = true;
          setState({ kind: "ready" });
        }}>Cancel</Button>
      </div>
    </div>}
    {state.kind === "uncertain" && <div className="flex flex-wrap gap-2">
      <Button size="sm" variant="primary" disabled={busy} onClick={submit}>
        {creation.isPending ? "Creating organization..." : "Retry creation"}
      </Button>
      <Button size="sm" disabled={creation.isPending || reloading} onClick={() => void reloadLatest()}>Check latest status</Button>
    </div>}
    {state.kind === "reload" && <Button size="sm" disabled={creation.isPending || reloading} onClick={async () => {
      if (await reloadLatest()) setState({ kind: "ready", message: state.message });
    }}>Reload latest details</Button>}
  </div>;
}
