import { useEffect, useId, type ReactNode } from "react";
import { toApiProblem, describeError } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Table, TableBody, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { formatStatusLabel } from "@/lib/format";

export function usePlatformAdminKey() {
  const { accessContext } = useAuth();
  return ["platform-administration", accessContext?.identityId, accessContext?.platformAuthority?.authzRevision] as const;
}

export function PlatformPageHeading({ title, description }: { title: string; description: string }) {
  return <header>
    <h1 className="text-2xl font-semibold tracking-tight">{title}</h1>
    <p className="mt-1 text-[13px] text-[var(--text-secondary)]">{description}</p>
  </header>;
}

export function PlatformReadState({ query, children }: {
  query: { isPending: boolean; isError: boolean; isFetchNextPageError?: boolean; error: unknown; refetch: () => unknown };
  children: ReactNode;
}) {
  const { refreshAccessContext } = useAuth();
  const problem = query.isError ? toApiProblem(query.error) : null;
  const denied = problem?.status === 403;
  useEffect(() => {
    if (denied) void refreshAccessContext().catch(() => undefined);
  }, [denied, refreshAccessContext]);
  if (query.isPending) return <LoadingState label="Loading..." />;
  if (query.isError && (denied || !query.isFetchNextPageError)) {
    return <ErrorState message={describeError(problem)} onRetry={() => { void query.refetch(); }} />;
  }
  return <>{children}</>;
}

export function PlatformResults({ columns, query, children }: {
  columns: string[];
  query: {
    hasNextPage: boolean;
    isFetching: boolean;
    isFetchNextPageError: boolean;
    fetchNextPage: () => unknown;
    error: unknown;
  };
  children: ReactNode[];
}) {
  if (!children.length) return <EmptyState title="No results" description="Try changing your filters." />;
  return <div className="space-y-3">
    <Table>
      <TableHeader><TableRow>{columns.map((column) => <TableHead key={column} scope="col">{column}</TableHead>)}</TableRow></TableHeader>
      <TableBody>{children}</TableBody>
    </Table>
    {query.isFetchNextPageError && <ErrorState message={describeError(query.error)} />}
    {query.hasNextPage && <Button disabled={query.isFetching} onClick={() => { void query.fetchNextPage(); }}>
      {query.isFetching ? "Loading..." : "Load more"}
    </Button>}
  </div>;
}

export function DirectoryFilters<Status extends string>({ label, email, statuses, onApply }: {
  label: string;
  email?: boolean;
  statuses: readonly Status[];
  onApply: (search: string, status?: Status) => void;
}) {
  const id = useId();
  return <form className="flex flex-wrap items-end gap-3" onSubmit={(event) => {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onApply(String(data.get("search") ?? "").trim(), statuses.find((status) => status === data.get("status")));
  }}>
    <div className="min-w-0 grow space-y-1 sm:max-w-xs">
      <Label htmlFor={`${id}-search`}>{label}</Label>
      <Input id={`${id}-search`} name="search" type={email ? "email" : "search"} maxLength={email ? 320 : 100} />
    </div>
    <div className="space-y-1">
      <Label htmlFor={`${id}-status`}>Status</Label>
      <Select id={`${id}-status`} name="status">
        <option value="">All statuses</option>
        {statuses.map((status) => <option key={status} value={status}>{formatStatusLabel(status)}</option>)}
      </Select>
    </div>
    <Button type="submit">Apply filters</Button>
  </form>;
}
