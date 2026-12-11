import * as React from "react";
import { useQuery } from "@tanstack/react-query";
import { Search } from "lucide-react";
import { Link, useParams } from "react-router-dom";
import { describeError, isEndpointNotImplemented } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import {
  listLinkedCodeEntities,
  searchWorkspaceKnowledge,
} from "@/api/workspaceExtendedApi";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { cn } from "@/lib/utils";

type KnowledgeScope = "ALL" | "DOCS" | "CODE";

/**
 * Workspace knowledge search and linked code entity trace view with graceful degradation
 * when candidate knowledge endpoints are not enabled.
 */
export function WorkspaceKnowledgePage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const [searchInput, setSearchInput] = React.useState("");
  const [submittedQuery, setSubmittedQuery] = React.useState("");
  const [scope, setScope] = React.useState<KnowledgeScope>("ALL");

  const searchQuery = useQuery({
    queryKey: queryKeys.workspaceKnowledge(workspaceId, submittedQuery),
    queryFn: ({ signal }) => searchWorkspaceKnowledge(workspaceId, submittedQuery, signal),
    enabled: Boolean(workspaceId),
    retry: false,
  });

  const entitiesQuery = useQuery({
    queryKey: queryKeys.workspaceLinkedEntities(workspaceId),
    queryFn: ({ signal }) => listLinkedCodeEntities(workspaceId, signal),
    enabled: Boolean(workspaceId),
    retry: false,
  });

  const searchNotImplemented =
    searchQuery.isError && isEndpointNotImplemented(searchQuery.error);
  const entitiesNotImplemented =
    entitiesQuery.isError && isEndpointNotImplemented(entitiesQuery.error);

  const docs = searchQuery.data ?? [];
  const entities = (entitiesQuery.data ?? []).filter((item) => {
    const q = searchInput.trim().toLowerCase();
    if (!q) return true;
    return (
      item.symbol.toLowerCase().includes(q) ||
      (item.documentTitle ?? "").toLowerCase().includes(q)
    );
  });

  return (
    <div className="space-y-4">
      <div className="border-b border-[var(--border-hairline)] pb-3.5">
        <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
          Knowledge Search &amp; Code Links
        </h1>
        <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
          Search published workspace knowledge and inspect live links between docs and code symbols.
        </p>
      </div>

      <Card className="p-4">
        <form
          className="flex flex-wrap items-end gap-3"
          onSubmit={(event) => {
            event.preventDefault();
            setSubmittedQuery(searchInput.trim());
          }}
        >
          <div className="min-w-[220px] flex-1 space-y-1">
            <Label htmlFor="workspace-knowledge-search">Search documents or code symbols</Label>
            <Input
              id="workspace-knowledge-search"
              type="search"
              value={searchInput}
              onChange={(event) => setSearchInput(event.target.value)}
              placeholder="Search refund, signature, or symbol..."
            />
          </div>
          <Button type="submit" variant="primary" size="sm">
            <Search className="h-3.5 w-3.5" aria-hidden="true" />
            Search
          </Button>
          <div className="flex flex-wrap gap-1.5">
            {(["ALL", "DOCS", "CODE"] as const).map((item) => (
              <button
                key={item}
                type="button"
                onClick={() => setScope(item)}
                className={cn(
                  "h-7 rounded-[4px] border px-2.5 text-xs font-medium",
                  scope === item
                    ? "border-[var(--accent-border)] bg-[var(--bg-selected)] font-semibold text-[var(--accent-hover)]"
                    : "border-[var(--border-default)] bg-[var(--bg-surface)] text-[var(--text-secondary)] hover:bg-[var(--bg-hover)]",
                )}
              >
                {item === "ALL" ? "All Results" : item === "DOCS" ? "Published Docs" : "Linked Code"}
              </button>
            ))}
          </div>
        </form>
      </Card>

      {searchNotImplemented || entitiesNotImplemented ? (
        <Alert variant="info">
          Knowledge Search and Linked Code Index are read-only or inactive in this environment until enabled by backend services.
        </Alert>
      ) : null}

      <div className="grid grid-cols-1 gap-4 lg:grid-cols-[minmax(0,1.1fr)_minmax(0,1fr)]">
        {scope !== "CODE" ? (
          <Card className="p-4">
            <div className="mb-3 flex items-center justify-between">
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">Published Documents</h2>
              <Lozenge>{docs.length}</Lozenge>
            </div>

            {searchQuery.isLoading ? (
              <LoadingState label="Searching workspace knowledge..." />
            ) : searchQuery.isError && !searchNotImplemented ? (
              <ErrorState
                message={describeError(searchQuery.error)}
                onRetry={() => void searchQuery.refetch()}
              />
            ) : docs.length === 0 ? (
              <EmptyState
                title={searchNotImplemented ? "Search index unavailable" : "No matching documents"}
                description={
                  searchNotImplemented
                    ? "Open Documents directly from the sidebar to read and author drafts."
                    : "Try a broader query or open the Documents workspace."
                }
              />
            ) : (
              <div className="space-y-2.5">
                {docs.map((item) => (
                  <div
                    key={item.documentId}
                    className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] p-3"
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <strong className="text-sm text-[var(--text-primary)]">{item.title}</strong>
                      {item.freshnessStatus ? (
                        <Lozenge tone={item.freshnessStatus === "SYNCED" ? "success" : "pending"}>
                          {item.freshnessStatus}
                        </Lozenge>
                      ) : null}
                    </div>
                    {item.excerpt ? (
                      <p className="mt-1 text-xs text-[var(--text-secondary)]">{item.excerpt}</p>
                    ) : null}
                    <div className="mt-2 flex items-center justify-between">
                      <span className="text-xs text-[var(--text-muted)]">
                        {item.collectionName ?? "Collection"}
                      </span>
                      <Link
                        to={`/workspaces/${workspaceId}/documents`}
                        state={{ openDocumentId: item.documentId }}
                        className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
                      >
                        Open Document
                      </Link>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </Card>
        ) : null}

        {scope !== "DOCS" ? (
          <Card className="p-4">
            <div className="mb-3 flex items-center justify-between">
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">
                Document &harr; Code Entity Links
              </h2>
              <Lozenge>{entities.length}</Lozenge>
            </div>

            {entitiesQuery.isLoading ? (
              <LoadingState label="Loading linked code symbols..." />
            ) : entitiesQuery.isError && !entitiesNotImplemented ? (
              <ErrorState
                message={describeError(entitiesQuery.error)}
                onRetry={() => void entitiesQuery.refetch()}
              />
            ) : entities.length === 0 ? (
              <EmptyState
                title={entitiesNotImplemented ? "Code links inactive" : "No linked code symbols"}
                description="Explicit document-source links appear here once synced."
              />
            ) : (
              <div className="overflow-x-auto">
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>Code Symbol</TableHead>
                      <TableHead>Linked Document</TableHead>
                      <TableHead>Status</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {entities.map((entity) => (
                      <TableRow key={entity.entityId}>
                        <TableCell className="font-mono-meta text-xs">{entity.symbol}</TableCell>
                        <TableCell className="text-xs">
                          {entity.documentTitle ?? entity.documentId ?? "—"}
                        </TableCell>
                        <TableCell>
                          <Lozenge tone={entity.driftStatus === "SYNCED" ? "success" : "pending"}>
                            {entity.driftStatus ?? "Tracked"}
                          </Lozenge>
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </div>
            )}
          </Card>
        ) : null}
      </div>
    </div>
  );
}
