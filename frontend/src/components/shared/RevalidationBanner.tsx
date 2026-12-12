import * as React from "react";
import { useMutation } from "@tanstack/react-query";
import { RefreshCw } from "lucide-react";
import {
  revalidateDocumentVersion,
  type RevalidationResponse,
} from "@/api/authoringApi";
import { describeError, getProblemCorrelationId } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { isAuthzErrorRequiringRefresh } from "@/api/queryKeys";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { shortId } from "@/lib/format";

export interface RevalidationBannerProps {
  versionId: string;
  etag: string | null;
  canRevalidate: boolean;
  onRevalidated: (response: RevalidationResponse) => Promise<void> | void;
}

/**
 * Displays stale source status for NEEDS_REVALIDATION versions and runs synchronous revalidation.
 */
export function RevalidationBanner({
  versionId,
  etag,
  canRevalidate,
  onRevalidated,
}: RevalidationBannerProps) {
  const { refreshAccessContext } = useAuth();
  const [lastResult, setLastResult] = React.useState<RevalidationResponse | null>(null);
  const [errorInfo, setErrorInfo] = React.useState<{ text: string; correlationId?: string } | null>(
    null,
  );

  React.useEffect(() => {
    setLastResult(null);
    setErrorInfo(null);
  }, [versionId]);

  const mutation = useMutation({
    mutationFn: async () => {
      if (!etag) {
        throw new Error("Refresh this version before running source revalidation.");
      }
      return revalidateDocumentVersion(versionId, etag);
    },
    onSuccess: async (result) => {
      setErrorInfo(null);
      setLastResult(result);
      await onRevalidated(result);
    },
    onError: (err) => {
      if (isAuthzErrorRequiringRefresh(err)) {
        void refreshAccessContext();
      }
      setLastResult(null);
      setErrorInfo({
        text: err instanceof Error && !("status" in err) ? err.message : describeError(err),
        correlationId: getProblemCorrelationId(err),
      });
    },
  });

  return (
    <div className="space-y-2">
      <Alert variant="warning">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="space-y-0.5">
            <div className="font-semibold">Source changed — revalidation required</div>
            <p className="text-xs">
              {canRevalidate
                ? "The bound repository changed since this version was verified. Check whether linked files are impacted before continuing."
                : "The bound repository changed since this version was verified. A user with permission for this workflow stage must revalidate it."}
            </p>
          </div>
          {canRevalidate ? (
            <Button
              type="button"
              size="sm"
              variant="primary"
              disabled={mutation.isPending || !etag}
              onClick={() => mutation.mutate()}
            >
              <RefreshCw
                className={`h-3.5 w-3.5 ${mutation.isPending ? "animate-spin" : ""}`}
                aria-hidden="true"
              />
              {mutation.isPending ? "Revalidating..." : "Revalidate Source"}
            </Button>
          ) : null}
        </div>
      </Alert>

      {lastResult?.code === "DOCUMENT_REVALIDATION_BLOCKED" ? (
        <Alert variant="danger">
          Revalidation blocked at commit{" "}
          <span className="font-mono-meta font-semibold">
            {shortId(lastResult.data.evaluatedHeadSha)}
          </span>
          : linked source files have relevant changes. Update the draft content or review against the new source before continuing.
        </Alert>
      ) : null}

      {errorInfo ? (
        <Alert variant="danger">
          <span>{errorInfo.text}</span>
          {errorInfo.correlationId ? (
            <span className="ml-2 font-mono-meta text-[11px] opacity-80">
              (Ref: {shortId(errorInfo.correlationId)})
            </span>
          ) : null}
        </Alert>
      ) : null}
    </div>
  );
}
