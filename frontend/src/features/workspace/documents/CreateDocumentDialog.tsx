import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation } from "@tanstack/react-query";
import { useForm } from "react-hook-form";
import { createDocument, type DocumentCreatedResponse } from "@/api/authoringApi";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { describeError } from "@/api/client/problem";
import { rememberSessionDocument } from "@/api/client/sessionDocuments";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import {
  createDocumentSchema,
  type CreateDocumentFormValues,
} from "@/features/workspace/documents/schemas";
import { shortId } from "@/lib/format";

export interface CreateDocumentDialogProps {
  open: boolean;
  workspaceId: string;
  repositoryIds?: string[];
  repositoryLabels?: Record<string, string>;
  onClose: () => void;
  onCreated: (doc: DocumentCreatedResponse) => void;
}

/**
 * Modal for creating a canonical document inside a workspace collection with idempotent retry safety.
 */
export function CreateDocumentDialog({
  open,
  workspaceId,
  repositoryIds = [],
  repositoryLabels,
  onClose,
  onCreated,
}: CreateDocumentDialogProps) {
  const idempotencyRef = React.useRef<{ payloadKey: string; key: string } | null>(null);
  const [selectedRepoPreset, setSelectedRepoPreset] = React.useState("");

  const form = useForm<CreateDocumentFormValues>({
    resolver: zodResolver(createDocumentSchema),
    defaultValues: {
      title: "",
      collectionId: "",
      repositoryConnectionId: "",
    },
  });

  const mutation = useMutation({
    mutationFn: async (values: CreateDocumentFormValues) => {
      const payloadKey = `${workspaceId}:${values.title}:${values.collectionId}:${values.repositoryConnectionId}`;
      if (!idempotencyRef.current || idempotencyRef.current.payloadKey !== payloadKey) {
        idempotencyRef.current = {
          payloadKey,
          key: createIdempotencyKey(),
        };
      }
      return createDocument(workspaceId, values, idempotencyRef.current.key);
    },
    onSuccess: (created) => {
      idempotencyRef.current = null;
      rememberSessionDocument({
        documentId: created.documentId,
        workspaceId: created.workspaceId,
        collectionId: created.collectionId,
        repositoryConnectionId: created.repositoryConnectionId,
        title: created.title,
        status: created.status,
      });
      form.reset();
      setSelectedRepoPreset("");
      onCreated(created);
      onClose();
    },
  });

  React.useEffect(() => {
    if (!open) {
      setSelectedRepoPreset("");
      mutation.reset();
    }
  }, [open]); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <Dialog
      open={open}
      onClose={onClose}
      title="New Document"
      description="Register a documentation record inside an active collection and repository."
    >
      <form
        onSubmit={form.handleSubmit((values) => mutation.mutate(values))}
        className="space-y-4"
        noValidate
      >
        {mutation.isError ? (
          <Alert variant="danger">{describeError(mutation.error)}</Alert>
        ) : null}

        <div className="space-y-1.5">
          <Label htmlFor="doc-title">Document Title</Label>
          <Input
            id="doc-title"
            placeholder="e.g., Payment Service Runbook"
            {...form.register("title")}
          />
          {form.formState.errors.title ? (
            <p className="text-xs text-[var(--danger-text)]">
              {form.formState.errors.title.message}
            </p>
          ) : null}
        </div>

        <div className="space-y-1.5">
          <Label htmlFor="doc-collection-id">Collection ID</Label>
          <Input
            id="doc-collection-id"
            placeholder="00000000-0000-0000-0000-000000000000"
            className="font-mono text-xs"
            {...form.register("collectionId")}
          />
          {form.formState.errors.collectionId ? (
            <p className="text-xs text-[var(--danger-text)]">
              {form.formState.errors.collectionId.message}
            </p>
          ) : null}
        </div>

        <div className="space-y-1.5">
          <Label htmlFor="doc-repo-connection-id">Repository Connection ID</Label>
          {repositoryIds.length > 0 ? (
            <Select
              aria-label="Verified repositories"
              value={selectedRepoPreset}
              onChange={(event) => {
                const value = event.target.value;
                setSelectedRepoPreset(value);
                if (value) {
                  form.setValue("repositoryConnectionId", value, { shouldValidate: true });
                }
              }}
              className="mb-1.5 font-mono text-xs"
            >
              <option value="">Select a verified repository or enter ID below...</option>
              {repositoryIds.map((repoId) => {
                const label = repositoryLabels?.[repoId];
                return (
                  <option key={repoId} value={repoId}>
                    {label ? `${label} (${shortId(repoId)})` : repoId}
                  </option>
                );
              })}
            </Select>
          ) : null}
          <Input
            id="doc-repo-connection-id"
            placeholder="00000000-0000-0000-0000-000000000000"
            className="font-mono text-xs"
            {...form.register("repositoryConnectionId")}
          />
          {form.formState.errors.repositoryConnectionId ? (
            <p className="text-xs text-[var(--danger-text)]">
              {form.formState.errors.repositoryConnectionId.message}
            </p>
          ) : null}
        </div>

        <div className="flex items-center justify-end gap-2 pt-2">
          <Button type="button" onClick={onClose} disabled={mutation.isPending}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" disabled={mutation.isPending}>
            {mutation.isPending ? "Creating..." : "Create Document"}
          </Button>
        </div>
      </form>
    </Dialog>
  );
}
