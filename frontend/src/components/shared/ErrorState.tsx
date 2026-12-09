import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";

export interface ErrorStateProps {
  title?: string;
  message: string;
  onRetry?: () => void;
  retryDisabled?: boolean;
}

/**
 * Recoverable error banner with an optional retry button.
 */
export function ErrorState({ title = "Unable to load data", message, onRetry, retryDisabled }: ErrorStateProps) {
  return (
    <Alert variant="danger">
      <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <p className="font-semibold">{title}</p>
          <p className="mt-0.5 text-[13px]">{message}</p>
        </div>
        {onRetry ? (
          <Button size="sm" onClick={onRetry} disabled={retryDisabled}>
            Try again
          </Button>
        ) : null}
      </div>
    </Alert>
  );
}
