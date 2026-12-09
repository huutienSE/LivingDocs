import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation } from "@tanstack/react-query";
import { useForm } from "react-hook-form";
import {
  createDraft,
  type DocumentDraftCreatedResponse,
} from "@/api/authoringApi";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { describeError } from "@/api/client/problem";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { Textarea } from "@/components/ui/textarea";
import {
  createDraftSchema,
  MAX_DRAFT_CONTENT_BYTES,
  type CreateDraftFormValues,
} from "@/features/workspace/documents/schemas";
import { utf8ByteLength } from "@/lib/format";

export interface CreateDraftDialogProps {
  open: boolean;
  documentId: string;
  onClose: () => void;
  onCreated: (draft: DocumentDraftCreatedResponse) => void;
}

/**
 * Modal for anchoring and creating a new manual draft version on a tracked branch or pull request.
 */
export function CreateDraftDialog({
  open,
  documentId,
  onClose,
  onCreated,
}: CreateDraftDialogProps) {
  const idempotencyRef = React.useRef<{ payloadKey: string; key: string } | null>(null);

  const form = useForm<CreateDraftFormValues>({
    resolver: zodResolver(createDraftSchema),
    defaultValues: {
      targetKind: "TRACKED_BRANCH",
      targetRef: "refs/heads/main",
      sourceRelationship: "CODE_RELATED",
      contentFormat: "MARKDOWN",
      explicitSha: "",
      content: "# Overview\n\nDescribe the behavior, configuration, and verification steps.\n",
    },
  });

  const contentValue = form.watch("content") ?? "";
  const targetKind = form.watch("targetKind");
  const byteCount = utf8ByteLength(contentValue);

  const mutation = useMutation({
    mutationFn: async (values: CreateDraftFormValues) => {
      const normalizedSha = values.explicitSha?.trim() ? values.explicitSha.trim() : null;
      const payloadKey = JSON.stringify({
        documentId,
        targetKind: values.targetKind,
        targetRef: values.targetRef,
        sourceRelationship: values.sourceRelationship,
        contentFormat: values.contentFormat,
        explicitSha: normalizedSha,
        content: values.content,
      });
      if (!idempotencyRef.current || idempotencyRef.current.payloadKey !== payloadKey) {
        idempotencyRef.current = {
          payloadKey,
          key: createIdempotencyKey(),
        };
      }
      return createDraft(
        documentId,
        {
          content: values.content,
          contentFormat: values.contentFormat,
          targetKind: values.targetKind,
          targetRef: values.targetRef,
          explicitSha: normalizedSha,
          sourceRelationship: values.sourceRelationship,
        },
        idempotencyRef.current.key,
      );
    },
    onSuccess: (created) => {
      idempotencyRef.current = null;
      onCreated(created);
      onClose();
    },
  });

  React.useEffect(() => {
    if (!open) {
      mutation.reset();
    }
  }, [open]); // eslint-disable-line react-hooks/exhaustive-deps

  return (
    <Dialog
      open={open}
      onClose={onClose}
      title="New Draft Version"
      description="Capture initial content linked to a repository branch or pull request."
      maxWidthClassName="max-w-2xl"
    >
      <form
        onSubmit={form.handleSubmit((values) => mutation.mutate(values))}
        className="space-y-4"
        noValidate
      >
        {mutation.isError ? (
          <Alert variant="danger">{describeError(mutation.error)}</Alert>
        ) : null}

        <div className="grid gap-3 sm:grid-cols-2">
          <div className="space-y-1.5">
            <Label htmlFor="draft-target-kind">Source Target</Label>
            <Select id="draft-target-kind" {...form.register("targetKind")}>
              <option value="TRACKED_BRANCH">Tracked branch</option>
              <option value="PR">Pull request</option>
            </Select>
          </div>

          <div className="space-y-1.5">
            <Label htmlFor="draft-target-ref">
              {targetKind === "TRACKED_BRANCH" ? "Branch Reference" : "Pull Request Number"}
            </Label>
            <Input
              id="draft-target-ref"
              placeholder={targetKind === "TRACKED_BRANCH" ? "refs/heads/main" : "42"}
              className="font-mono text-xs"
              {...form.register("targetRef")}
            />
            {form.formState.errors.targetRef ? (
              <p className="text-xs text-[var(--danger-text)]">
                {form.formState.errors.targetRef.message}
              </p>
            ) : null}
          </div>
        </div>

        <div className="grid gap-3 sm:grid-cols-2">
          <div className="space-y-1.5">
            <Label htmlFor="draft-relationship">Source Relationship</Label>
            <Select id="draft-relationship" {...form.register("sourceRelationship")}>
              <option value="CODE_RELATED">Code-related change</option>
              <option value="INDEPENDENT">Repository context</option>
            </Select>
          </div>

          <div className="space-y-1.5">
            <Label htmlFor="draft-format">Content Format</Label>
            <Select id="draft-format" {...form.register("contentFormat")}>
              <option value="MARKDOWN">Markdown</option>
              <option value="TEXT">Plain text</option>
            </Select>
          </div>
        </div>

        <div className="space-y-1.5">
          <Label htmlFor="draft-explicit-sha">Commit SHA (optional)</Label>
          <Input
            id="draft-explicit-sha"
            placeholder="Optional 40-character hexadecimal SHA"
            className="font-mono text-xs"
            {...form.register("explicitSha")}
          />
          {form.formState.errors.explicitSha ? (
            <p className="text-xs text-[var(--danger-text)]">
              {form.formState.errors.explicitSha.message}
            </p>
          ) : null}
        </div>

        <div className="space-y-1.5">
          <div className="flex items-center justify-between">
            <Label htmlFor="draft-initial-content">Draft Content</Label>
            <span className="font-mono-meta text-[11px] text-[var(--text-muted)]">
              {byteCount.toLocaleString()} / {MAX_DRAFT_CONTENT_BYTES.toLocaleString()} bytes
            </span>
          </div>
          <Textarea
            id="draft-initial-content"
            rows={8}
            className="font-mono text-xs"
            {...form.register("content")}
          />
          {form.formState.errors.content ? (
            <p className="text-xs text-[var(--danger-text)]">
              {form.formState.errors.content.message}
            </p>
          ) : null}
        </div>

        <div className="flex items-center justify-end gap-2 pt-2">
          <Button type="button" onClick={onClose} disabled={mutation.isPending}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" disabled={mutation.isPending}>
            {mutation.isPending ? "Creating draft..." : "Create Draft"}
          </Button>
        </div>
      </form>
    </Dialog>
  );
}
