import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { FilePlus2, FolderOpen, RefreshCw, Save, Send } from "lucide-react";
import { useForm } from "react-hook-form";
import { useLocation, useNavigate, useParams } from "react-router-dom";
import {
  getDocument,
  getDocumentVersion,
  getDocumentVersions,
  getVersionEvidence,
  patchDraftContent,
  submitForReview,
} from "@/api/authoringApi";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import {
  createWorkspaceCollection,
  createWorkspaceTemplate,
  listWorkspaceCollections,
  listWorkspaceTemplates,
} from "@/api/workspaceExtendedApi";
import { ApiProblemError, describeError, isEndpointNotImplemented } from "@/api/client/problem";
import {
  getSessionDocuments,
  rememberSessionDocument,
  subscribeSessionDocuments,
} from "@/api/client/sessionDocuments";
import { listAllWorkspaceRepositoryConnections } from "@/api/githubIntegrationApi";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Dialog } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { Textarea } from "@/components/ui/textarea";
import { CreateDocumentDialog } from "@/features/workspace/documents/CreateDocumentDialog";
import { CreateDraftDialog } from "@/features/workspace/documents/CreateDraftDialog";
import {
  MAX_DRAFT_CONTENT_BYTES,
  openDocumentSchema,
  submitForReviewSchema,
  type OpenDocumentFormValues,
  type SubmitForReviewFormValues,
} from "@/features/workspace/documents/schemas";
import { formatDateTime, formatWorkflowLabel, shortId, statusTone, utf8ByteLength } from "@/lib/format";

type DetailTab = "content" | "evidence";
type DocSection = "documents" | "collections" | "templates";

/**
 * Developer Authoring workspace page for creating documents, editing draft Markdown with optimistic
 * concurrency control, inspecting evidence, and submitting drafts for Staff Review.
 */
export function WorkspaceDocumentsPage() {
  const { workspaceId = "" } = useParams<{ workspaceId: string }>();
  const location = useLocation();
  const navigate = useNavigate();
  const { accessContext, refreshAccessContext } = useAuth();
  const queryClient = useQueryClient();

  const workspaceGrant = React.useMemo(
    () => accessContext?.workspaceGrants.find((g) => g.workspaceId === workspaceId),
    [accessContext, workspaceId],
  );
  const canAuthor = Boolean(workspaceGrant?.permissions.includes("DOCUMENT_AUTHOR"));
  const hasWorkspaceView = Boolean(workspaceGrant?.permissions.includes("WORKSPACE_VIEW"));
  const verifiedRepositoryIds = workspaceGrant?.repositoryIds ?? [];

  const connectionsQuery = useQuery({
    queryKey: queryKeys.workspaceRepositoryConnections(workspaceId),
    queryFn: ({ signal }) => listAllWorkspaceRepositoryConnections(workspaceId, signal),
    enabled: Boolean(workspaceId && hasWorkspaceView),
    retry: false,
  });

  const repoLabels = React.useMemo(() => {
    const map: Record<string, string> = {};
    for (const conn of connectionsQuery.data ?? []) {
      if (conn.repositoryFullName) {
        map[conn.repositoryConnectionId] = conn.repositoryFullName;
      }
    }
    return map;
  }, [connectionsQuery.data]);

  const sessionDocs = React.useSyncExternalStore(
    subscribeSessionDocuments,
    () => getSessionDocuments(workspaceId),
    () => getSessionDocuments(workspaceId),
  );

  const [selectedDocumentId, setSelectedDocumentId] = React.useState<string>("");
  const [selectedVersionId, setSelectedVersionId] = React.useState<string>("");
  const [activeTab, setActiveTab] = React.useState<DetailTab>("content");
  const [docSection, setDocSection] = React.useState<DocSection>("documents");
  const [newCollectionName, setNewCollectionName] = React.useState("");
  const [newCollectionDesc, setNewCollectionDesc] = React.useState("");
  const [newTemplateName, setNewTemplateName] = React.useState("");
  const [newTemplateBody, setNewTemplateBody] = React.useState("## Overview\n\n## Details\n");
  const [sectionNotice, setSectionNotice] = React.useState<{
    variant: "success" | "info" | "danger";
    text: string;
  } | null>(null);
  const [createDocOpen, setCreateDocOpen] = React.useState(false);
  const [createDraftOpen, setCreateDraftOpen] = React.useState(false);
  const [submitDialogOpen, setSubmitDialogOpen] = React.useState(false);

  const [editorText, setEditorText] = React.useState("");
  const [activeEtag, setActiveEtag] = React.useState<string | null>(null);
  const [editorDirty, setEditorDirty] = React.useState(false);
  const [hasServerUpdate, setHasServerUpdate] = React.useState(false);
  const [banner, setBanner] = React.useState<{
    variant: "success" | "danger" | "info";
    text: string;
  } | null>(null);

  const syncedVersionIdRef = React.useRef<string>("");
  const editorDirtyRef = React.useRef(false);
  editorDirtyRef.current = editorDirty;
  const editorTextRef = React.useRef("");
  editorTextRef.current = editorText;
  const submitIdempotencyRef = React.useRef<{ payloadKey: string; key: string } | null>(null);

  const openForm = useForm<OpenDocumentFormValues>({
    resolver: zodResolver(openDocumentSchema),
    defaultValues: { documentId: "" },
  });

  const submitForm = useForm<SubmitForReviewFormValues>({
    resolver: zodResolver(submitForReviewSchema),
    defaultValues: { note: "" },
  });

  React.useEffect(() => {
    const requestedDocId = (location.state as { openDocumentId?: string } | null)?.openDocumentId ?? "";
    setSelectedDocumentId(requestedDocId);
    setSelectedVersionId("");
    setEditorText("");
    setActiveEtag(null);
    setEditorDirty(false);
    setHasServerUpdate(false);
    syncedVersionIdRef.current = "";
    setBanner(null);
  }, [workspaceId, location.state]);

  React.useEffect(() => {
    if (!selectedDocumentId && sessionDocs.length > 0) {
      setSelectedDocumentId(sessionDocs[0].documentId);
    }
  }, [selectedDocumentId, sessionDocs]);

  const docQuery = useQuery({
    queryKey: queryKeys.documentDetail(selectedDocumentId),
    queryFn: () => getDocument(selectedDocumentId),
    enabled: Boolean(selectedDocumentId),
  });

  React.useEffect(() => {
    if (docQuery.data) {
      rememberSessionDocument({
        documentId: docQuery.data.documentId,
        workspaceId: docQuery.data.workspaceId,
        collectionId: docQuery.data.collectionId,
        repositoryConnectionId: docQuery.data.repositoryConnectionId,
        title: docQuery.data.title,
        status: docQuery.data.status,
        latestVersionId: docQuery.data.latestVersionId,
      });
    }
  }, [docQuery.data]);

  const versionsQuery = useQuery({
    queryKey: queryKeys.documentVersions(selectedDocumentId, 0, 20),
    queryFn: () => getDocumentVersions(selectedDocumentId, 0, 20),
    enabled: Boolean(selectedDocumentId),
  });

  React.useEffect(() => {
    const items = versionsQuery.data?.items ?? [];
    if (items.length === 0) {
      setSelectedVersionId("");
      return;
    }
    if (!items.some((v) => v.versionId === selectedVersionId)) {
      const preferred =
        docQuery.data?.latestVersionId &&
        items.some((v) => v.versionId === docQuery.data?.latestVersionId)
          ? docQuery.data.latestVersionId
          : items[0].versionId;
      setSelectedVersionId(preferred);
    }
  }, [versionsQuery.data, docQuery.data?.latestVersionId, selectedVersionId]);

  const versionQuery = useQuery({
    queryKey: queryKeys.documentVersion(selectedVersionId),
    queryFn: () => getDocumentVersion(selectedVersionId),
    enabled: Boolean(selectedVersionId),
  });

  const evidenceQuery = useQuery({
    queryKey: queryKeys.documentEvidence(selectedVersionId, 0, 20),
    queryFn: () => getVersionEvidence(selectedVersionId, 0, 20),
    enabled: Boolean(selectedVersionId) && activeTab === "evidence",
  });

  React.useEffect(() => {
    const res = versionQuery.data;
    if (!res) {
      return;
    }
    setActiveEtag(res.etag);
    const serverContent = res.data.content ?? "";

    if (syncedVersionIdRef.current !== res.data.versionId) {
      syncedVersionIdRef.current = res.data.versionId;
      setEditorText(serverContent);
      setEditorDirty(false);
      setHasServerUpdate(false);
      return;
    }

    if (!editorDirtyRef.current) {
      setEditorText(serverContent);
      setHasServerUpdate(false);
      return;
    }

    if (serverContent !== editorTextRef.current) {
      setHasServerUpdate(true);
    }
  }, [versionQuery.data]);

  const openDocumentMutation = useMutation({
    mutationFn: (documentId: string) => getDocument(documentId),
    onSuccess: (doc) => {
      if (doc.workspaceId !== workspaceId) {
        const hasTargetGrant = Boolean(
          accessContext?.workspaceGrants.some((g) => g.workspaceId === doc.workspaceId),
        );
        if (!hasTargetGrant) {
          setBanner({
            variant: "danger",
            text: "This document belongs to a different workspace.",
          });
          return;
        }
        rememberSessionDocument({
          documentId: doc.documentId,
          workspaceId: doc.workspaceId,
          collectionId: doc.collectionId,
          repositoryConnectionId: doc.repositoryConnectionId,
          title: doc.title,
          status: doc.status,
          latestVersionId: doc.latestVersionId,
        });
        openForm.reset();
        setBanner(null);
        navigate(`/workspaces/${doc.workspaceId}/documents`, {
          state: { openDocumentId: doc.documentId },
        });
        return;
      }

      rememberSessionDocument({
        documentId: doc.documentId,
        workspaceId: doc.workspaceId,
        collectionId: doc.collectionId,
        repositoryConnectionId: doc.repositoryConnectionId,
        title: doc.title,
        status: doc.status,
        latestVersionId: doc.latestVersionId,
      });
      setSelectedDocumentId(doc.documentId);
      setSelectedVersionId(doc.latestVersionId ?? "");
      setBanner(null);
      openForm.reset();
    },
    onError: (err) => {
      if (isAuthzErrorRequiringRefresh(err)) {
        void refreshAccessContext();
      }
      setBanner({ variant: "danger", text: describeError(err) });
    },
  });

  const saveContentMutation = useMutation({
    mutationFn: async () => {
      if (!selectedVersionId || !activeEtag) {
        throw new ApiProblemError({
          status: 428,
          code: "PRECONDITION_REQUIRED",
        });
      }
      if (!editorText || editorText.trim().length === 0) {
        throw new Error("Draft content cannot be empty.");
      }
      if (editorText.includes("\0")) {
        throw new Error("Draft content cannot contain null characters.");
      }
      if (utf8ByteLength(editorText) > MAX_DRAFT_CONTENT_BYTES) {
        throw new Error("Draft content cannot exceed 262,144 UTF-8 bytes.");
      }
      return patchDraftContent(selectedVersionId, editorText, activeEtag);
    },
    onSuccess: async (updated) => {
      if (updated.etag) {
        setActiveEtag(updated.etag);
      }
      setEditorDirty(false);
      setHasServerUpdate(false);
      setBanner({ variant: "success", text: "Draft content saved." });
      await Promise.all([
        queryClient.invalidateQueries({
          queryKey: queryKeys.documentVersion(selectedVersionId),
        }),
        queryClient.invalidateQueries({
          queryKey: queryKeys.documentVersions(selectedDocumentId),
        }),
      ]);
    },
    onError: async (err) => {
      if (isAuthzErrorRequiringRefresh(err)) {
        void refreshAccessContext();
      }
      if (
        err instanceof ApiProblemError &&
        (err.status === 409 || err.status === 412 || err.status === 428)
      ) {
        await queryClient.invalidateQueries({
          queryKey: queryKeys.documentVersion(selectedVersionId),
        });
      }
      setBanner({
        variant: "danger",
        text: err instanceof Error && !(err instanceof ApiProblemError) ? err.message : describeError(err),
      });
    },
  });

  const submitMutation = useMutation({
    mutationFn: async (values: SubmitForReviewFormValues) => {
      if (!selectedVersionId || !activeEtag) {
        throw new ApiProblemError({
          status: 428,
          code: "PRECONDITION_REQUIRED",
        });
      }
      const trimmedNote = values.note?.trim() ?? "";
      const payloadKey = `${selectedVersionId}:${activeEtag}:${trimmedNote}`;
      if (!submitIdempotencyRef.current || submitIdempotencyRef.current.payloadKey !== payloadKey) {
        submitIdempotencyRef.current = {
          payloadKey,
          key: createIdempotencyKey(),
        };
      }
      return submitForReview(
        selectedVersionId,
        activeEtag,
        trimmedNote || null,
        submitIdempotencyRef.current.key,
      );
    },
    onSuccess: async (updated) => {
      submitIdempotencyRef.current = null;
      if (updated.etag) {
        setActiveEtag(updated.etag);
      }
      setSubmitDialogOpen(false);
      submitForm.reset();
      setBanner({
        variant: "success",
        text: "Draft submitted for Staff Review.",
      });
      await Promise.all([
        queryClient.invalidateQueries({
          queryKey: queryKeys.documentVersion(selectedVersionId),
        }),
        queryClient.invalidateQueries({
          queryKey: queryKeys.documentVersions(selectedDocumentId),
        }),
        queryClient.invalidateQueries({
          queryKey: queryKeys.reviewQueue(),
        }),
      ]);
    },
    onError: async (err) => {
      if (isAuthzErrorRequiringRefresh(err)) {
        void refreshAccessContext();
      }
      if (
        err instanceof ApiProblemError &&
        (err.status === 409 || err.status === 412 || err.status === 428)
      ) {
        await queryClient.invalidateQueries({
          queryKey: queryKeys.documentVersion(selectedVersionId),
        });
      }
      setBanner({ variant: "danger", text: describeError(err) });
    },
  });

  const activeVersion = versionQuery.data?.data;
  const isDraftEditable = activeVersion?.state === "DRAFT";
  const collectionsQuery = useQuery({
    queryKey: queryKeys.workspaceCollections(workspaceId),
    queryFn: ({ signal }) => listWorkspaceCollections(workspaceId, signal),
    enabled: Boolean(workspaceId && docSection === "collections"),
    retry: false,
  });

  const templatesQuery = useQuery({
    queryKey: queryKeys.workspaceTemplates(workspaceId),
    queryFn: ({ signal }) => listWorkspaceTemplates(workspaceId, signal),
    enabled: Boolean(workspaceId && docSection === "templates"),
    retry: false,
  });

  const createCollectionMutation = useMutation({
    mutationFn: () =>
      createWorkspaceCollection(workspaceId, {
        name: newCollectionName.trim(),
        description: newCollectionDesc.trim() || undefined,
      }),
    onSuccess: async () => {
      setNewCollectionName("");
      setNewCollectionDesc("");
      setSectionNotice({ variant: "success", text: "Collection created." });
      await queryClient.invalidateQueries({ queryKey: queryKeys.workspaceCollections(workspaceId) });
    },
    onError: (err) => {
      setSectionNotice({
        variant: isEndpointNotImplemented(err) ? "info" : "danger",
        text: isEndpointNotImplemented(err)
          ? "Collection creation is not enabled in this environment yet."
          : describeError(err),
      });
    },
  });

  const createTemplateMutation = useMutation({
    mutationFn: () =>
      createWorkspaceTemplate(workspaceId, {
        name: newTemplateName.trim(),
        content: newTemplateBody,
      }),
    onSuccess: async () => {
      setNewTemplateName("");
      setSectionNotice({ variant: "success", text: "Template created." });
      await queryClient.invalidateQueries({ queryKey: queryKeys.workspaceTemplates(workspaceId) });
    },
    onError: (err) => {
      setSectionNotice({
        variant: isEndpointNotImplemented(err) ? "info" : "danger",
        text: isEndpointNotImplemented(err)
          ? "Template creation is not enabled in this environment yet."
          : describeError(err),
      });
    },
  });

  const contentBytes = utf8ByteLength(editorText);
  const contentTooLarge = contentBytes > MAX_DRAFT_CONTENT_BYTES;
  const contentBlank = editorText.trim().length === 0;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-xl font-semibold text-[var(--text-primary)]">Documents</h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Create documents, edit draft content, inspect evidence, and submit versions for review.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <form
            onSubmit={openForm.handleSubmit((values) =>
              openDocumentMutation.mutate(values.documentId),
            )}
            className="flex items-center gap-1.5"
            noValidate
          >
            <Input
              aria-label="Open document by ID"
              placeholder="Paste Document ID to open..."
              className="w-64 font-mono text-xs"
              {...openForm.register("documentId")}
            />
            <Button type="submit" disabled={openDocumentMutation.isPending}>
              <FolderOpen className="h-3.5 w-3.5" aria-hidden="true" />
              Open
            </Button>
          </form>

          <Button
            variant="primary"
            onClick={() => setCreateDocOpen(true)}
            disabled={!canAuthor}
            title={!canAuthor ? "Author permissions are required" : undefined}
          >
            <FilePlus2 className="h-3.5 w-3.5" aria-hidden="true" />
            New Document
          </Button>
        </div>
      </div>

      <div className="flex flex-wrap items-center gap-1 border-b border-[var(--border-hairline)]">
        {([
          { id: "documents", label: "Documents" },
          { id: "collections", label: "Collections" },
          { id: "templates", label: "Templates" },
        ] as const).map((tab) => (
          <button
            key={tab.id}
            type="button"
            onClick={() => {
              setDocSection(tab.id);
              setSectionNotice(null);
            }}
            className={`border-b-2 px-3 py-2 text-[13px] font-medium ${
              docSection === tab.id
                ? "border-[var(--accent-primary)] font-semibold text-[var(--accent-hover)]"
                : "border-transparent text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
            }`}
          >
            {tab.label}
          </button>
        ))}
      </div>

      {sectionNotice ? <Alert variant={sectionNotice.variant}>{sectionNotice.text}</Alert> : null}

      {docSection === "collections" ? (
        <div className="grid gap-4 lg:grid-cols-[minmax(0,1.15fr)_minmax(0,1fr)]">
          <Card>
            <CardHeader>
              <CardTitle>Workspace Collections</CardTitle>
            </CardHeader>
            <CardContent className="p-0">
              {collectionsQuery.isLoading ? (
                <div className="p-4">
                  <LoadingState label="Loading collections..." />
                </div>
              ) : collectionsQuery.isError && isEndpointNotImplemented(collectionsQuery.error) ? (
                <div className="p-4">
                  <Alert variant="info">
                    Workspace collections management is read-only until enabled in this environment.
                  </Alert>
                </div>
              ) : collectionsQuery.isError ? (
                <div className="p-4">
                  <ErrorState
                    message={describeError(collectionsQuery.error)}
                    onRetry={() => void collectionsQuery.refetch()}
                  />
                </div>
              ) : !(collectionsQuery.data?.length) ? (
                <div className="p-4">
                  <EmptyState
                    title="No collections yet"
                    description="Create a collection to organize related documents."
                  />
                </div>
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>Collection</TableHead>
                      <TableHead>Documents</TableHead>
                      <TableHead>ID</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {collectionsQuery.data.map((col) => (
                      <TableRow key={col.collectionId}>
                        <TableCell>
                          <div className="font-medium text-[var(--text-primary)]">{col.name}</div>
                          {col.description ? (
                            <div className="text-xs text-[var(--text-secondary)]">{col.description}</div>
                          ) : null}
                        </TableCell>
                        <TableCell className="tabular-nums">{col.documentCount ?? "—"}</TableCell>
                        <TableCell><CopyableId value={col.collectionId} /></TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              )}
            </CardContent>
          </Card>

          <Card className="h-fit p-4">
            <h2 className="mb-3 text-sm font-semibold text-[var(--text-primary)]">Create Collection</h2>
            <form
              className="space-y-3"
              onSubmit={(event) => {
                event.preventDefault();
                if (newCollectionName.trim()) {
                  createCollectionMutation.mutate();
                }
              }}
            >
              <div className="space-y-1">
                <Label htmlFor="ws-collection-name">Collection Name</Label>
                <Input
                  id="ws-collection-name"
                  value={newCollectionName}
                  onChange={(event) => setNewCollectionName(event.target.value)}
                  placeholder="e.g. API Reference"
                />
              </div>
              <div className="space-y-1">
                <Label htmlFor="ws-collection-desc">Description</Label>
                <Textarea
                  id="ws-collection-desc"
                  rows={3}
                  value={newCollectionDesc}
                  onChange={(event) => setNewCollectionDesc(event.target.value)}
                  placeholder="Scope of documents grouped in this collection..."
                />
              </div>
              <Button
                type="submit"
                variant="primary"
                size="sm"
                disabled={!newCollectionName.trim() || createCollectionMutation.isPending}
              >
                {createCollectionMutation.isPending ? "Creating..." : "Create Collection"}
              </Button>
            </form>
          </Card>
        </div>
      ) : docSection === "templates" ? (
        <div className="grid gap-4 lg:grid-cols-[minmax(0,1.15fr)_minmax(0,1fr)]">
          <Card>
            <CardHeader>
              <CardTitle>Document Templates</CardTitle>
            </CardHeader>
            <CardContent className="p-0">
              {templatesQuery.isLoading ? (
                <div className="p-4">
                  <LoadingState label="Loading templates..." />
                </div>
              ) : templatesQuery.isError && isEndpointNotImplemented(templatesQuery.error) ? (
                <div className="p-4">
                  <Alert variant="info">
                    Workspace templates are read-only until enabled in this environment.
                  </Alert>
                </div>
              ) : templatesQuery.isError ? (
                <div className="p-4">
                  <ErrorState
                    message={describeError(templatesQuery.error)}
                    onRetry={() => void templatesQuery.refetch()}
                  />
                </div>
              ) : !(templatesQuery.data?.length) ? (
                <div className="p-4">
                  <EmptyState
                    title="No templates yet"
                    description="Create a starter template to standardize draft authoring."
                  />
                </div>
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>Template Name</TableHead>
                      <TableHead>Category</TableHead>
                      <TableHead>Status</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {templatesQuery.data.map((tpl) => (
                      <TableRow key={tpl.templateId}>
                        <TableCell className="font-medium">{tpl.name}</TableCell>
                        <TableCell>{tpl.category ?? "General"}</TableCell>
                        <TableCell>
                          <Lozenge tone="success">{tpl.status ?? "Active"}</Lozenge>
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              )}
            </CardContent>
          </Card>

          <Card className="h-fit p-4">
            <h2 className="mb-3 text-sm font-semibold text-[var(--text-primary)]">Create Template</h2>
            <form
              className="space-y-3"
              onSubmit={(event) => {
                event.preventDefault();
                if (newTemplateName.trim()) {
                  createTemplateMutation.mutate();
                }
              }}
            >
              <div className="space-y-1">
                <Label htmlFor="ws-template-name">Template Title</Label>
                <Input
                  id="ws-template-name"
                  value={newTemplateName}
                  onChange={(event) => setNewTemplateName(event.target.value)}
                  placeholder="e.g. REST Endpoint Reference"
                />
              </div>
              <div className="space-y-1">
                <Label htmlFor="ws-template-body">Starter Markdown Structure</Label>
                <Textarea
                  id="ws-template-body"
                  rows={5}
                  className="font-mono text-xs"
                  value={newTemplateBody}
                  onChange={(event) => setNewTemplateBody(event.target.value)}
                />
              </div>
              <Button
                type="submit"
                variant="primary"
                size="sm"
                disabled={!newTemplateName.trim() || createTemplateMutation.isPending}
              >
                {createTemplateMutation.isPending ? "Saving..." : "Save Template"}
              </Button>
            </form>
          </Card>
        </div>
      ) : (
      <>
      {!canAuthor ? (
        <Alert variant="info">
          You have read-only access in this workspace. Creating, editing, and submitting drafts require author permissions.
        </Alert>
      ) : null}

      {openForm.formState.errors.documentId ? (
        <Alert variant="danger">{openForm.formState.errors.documentId.message}</Alert>
      ) : null}

      {banner ? <Alert variant={banner.variant}>{banner.text}</Alert> : null}

      <div className="grid gap-4 lg:grid-cols-[280px_1fr]">
        <Card className="h-fit">
          <CardHeader>
            <CardTitle>Session Documents</CardTitle>
          </CardHeader>
          <CardContent className="p-0">
            {sessionDocs.length === 0 ? (
              <div className="p-4">
                <EmptyState
                  title="No documents loaded"
                  description="Create a new document or paste a Document ID above."
                />
              </div>
            ) : (
              <ul className="divide-y divide-[var(--border-hairline)]">
                {sessionDocs.map((doc) => {
                  const selected = doc.documentId === selectedDocumentId;
                  return (
                    <li key={doc.documentId}>
                      <button
                        type="button"
                        onClick={() => {
                          setSelectedDocumentId(doc.documentId);
                          setSelectedVersionId(doc.latestVersionId ?? "");
                          setBanner(null);
                        }}
                        className={`flex w-full flex-col gap-1 px-4 py-3 text-left transition-colors ${
                          selected
                            ? "bg-[var(--accent-tint)]"
                            : "hover:bg-[var(--bg-subtle)]"
                        }`}
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="truncate text-[13px] font-semibold text-[var(--text-primary)]">
                            {doc.title}
                          </span>
                          <Lozenge tone={statusTone(doc.status)}>
                            {formatWorkflowLabel(doc.status)}
                          </Lozenge>
                        </div>
                        <span className="font-mono-meta text-[11px] text-[var(--text-muted)]">
                          {shortId(doc.documentId)}
                        </span>
                      </button>
                    </li>
                  );
                })}
              </ul>
            )}
          </CardContent>
        </Card>

        <div className="space-y-4">
          {!selectedDocumentId ? (
            <Card>
              <CardContent>
                <EmptyState
                  title="Select or create a document"
                  description="Choose a document from the left list, paste a Document ID, or create a new document to start drafting."
                  action={
                    <Button
                      variant="primary"
                      onClick={() => setCreateDocOpen(true)}
                      disabled={!canAuthor}
                      title={!canAuthor ? "Author permissions are required" : undefined}
                    >
                      New Document
                    </Button>
                  }
                />
              </CardContent>
            </Card>
          ) : docQuery.isLoading ? (
            <LoadingState label="Loading document details..." />
          ) : docQuery.isError ? (
            <ErrorState
              message={describeError(docQuery.error)}
              onRetry={() => void docQuery.refetch()}
            />
          ) : docQuery.data ? (
            <>
              <Card>
                <CardContent className="flex flex-wrap items-start justify-between gap-4">
                  <div className="space-y-2">
                    <div className="flex flex-wrap items-center gap-2">
                      <h2 className="text-lg font-semibold text-[var(--text-primary)]">
                        {docQuery.data.title}
                      </h2>
                      <Lozenge tone={statusTone(docQuery.data.status)}>
                        {formatWorkflowLabel(docQuery.data.status)}
                      </Lozenge>
                    </div>
                    <div className="flex flex-wrap items-center gap-4 text-xs text-[var(--text-secondary)]">
                      <span className="inline-flex items-center gap-1">
                        Document <CopyableId value={docQuery.data.documentId} />
                      </span>
                      <span className="inline-flex items-center gap-1">
                        Collection <CopyableId value={docQuery.data.collectionId} />
                      </span>
                      {docQuery.data.repositoryConnectionId ? (
                        <span className="inline-flex items-center gap-1.5">
                          Repository{" "}
                          {repoLabels[docQuery.data.repositoryConnectionId] ? (
                            <span className="font-medium text-[var(--text-primary)]">
                              {repoLabels[docQuery.data.repositoryConnectionId]}
                            </span>
                          ) : null}
                          <CopyableId value={docQuery.data.repositoryConnectionId} />
                        </span>
                      ) : null}
                    </div>
                  </div>

                  <div className="flex items-center gap-2">
                    <Button
                      onClick={() => {
                        void docQuery.refetch();
                        void versionsQuery.refetch();
                        if (selectedVersionId) {
                          void versionQuery.refetch();
                        }
                      }}
                    >
                      <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                      Refresh
                    </Button>
                    <Button
                      variant="primary"
                      onClick={() => setCreateDraftOpen(true)}
                      disabled={!canAuthor}
                      title={!canAuthor ? "Author permissions are required" : undefined}
                    >
                      New Draft
                    </Button>
                  </div>
                </CardContent>
              </Card>

              <Card>
                <CardHeader className="flex flex-wrap items-center justify-between gap-3">
                  <div className="flex flex-wrap items-center gap-3">
                    <div className="flex items-center gap-2">
                      <Label htmlFor="version-selector" className="text-xs">
                        Version
                      </Label>
                      <Select
                        id="version-selector"
                        value={selectedVersionId}
                        onChange={(e) => {
                          setSelectedVersionId(e.target.value);
                          setBanner(null);
                        }}
                        className="h-8 min-w-52 text-xs"
                        disabled={(versionsQuery.data?.items.length ?? 0) === 0}
                      >
                        {(versionsQuery.data?.items ?? []).length === 0 ? (
                          <option value="">No versions yet</option>
                        ) : (
                          versionsQuery.data?.items.map((v) => (
                            <option key={v.versionId} value={v.versionId}>
                              v{v.versionNo} · {formatWorkflowLabel(v.state)}
                              {v.reviewStage ? ` (${formatWorkflowLabel(v.reviewStage)})` : ""}
                            </option>
                          ))
                        )}
                      </Select>
                    </div>

                    {activeVersion ? (
                      <div className="flex items-center gap-1.5">
                        <Lozenge tone={statusTone(activeVersion.state)}>
                          {formatWorkflowLabel(activeVersion.state)}
                        </Lozenge>
                        {activeVersion.reviewStage ? (
                          <Lozenge tone={statusTone(activeVersion.reviewStage)}>
                            {formatWorkflowLabel(activeVersion.reviewStage)}
                          </Lozenge>
                        ) : null}
                        <span className="font-mono-meta text-[11px] text-[var(--text-muted)]">
                          rev {activeVersion.revision}
                        </span>
                      </div>
                    ) : null}
                  </div>

                  {selectedVersionId ? (
                    <div className="flex items-center gap-1 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] p-0.5">
                      <button
                        type="button"
                        onClick={() => setActiveTab("content")}
                        className={`rounded-[3px] px-2.5 py-1 text-xs font-medium ${
                          activeTab === "content"
                            ? "bg-[var(--bg-surface)] text-[var(--text-primary)] shadow-none"
                            : "text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
                        }`}
                      >
                        Content
                      </button>
                      <button
                        type="button"
                        onClick={() => setActiveTab("evidence")}
                        className={`rounded-[3px] px-2.5 py-1 text-xs font-medium ${
                          activeTab === "evidence"
                            ? "bg-[var(--bg-surface)] text-[var(--text-primary)] shadow-none"
                            : "text-[var(--text-secondary)] hover:text-[var(--text-primary)]"
                        }`}
                      >
                        Source &amp; Evidence
                      </button>
                    </div>
                  ) : null}
                </CardHeader>

                <CardContent>
                  {versionsQuery.isLoading ? (
                    <LoadingState label="Loading version history..." />
                  ) : (versionsQuery.data?.items.length ?? 0) === 0 ? (
                    <EmptyState
                      title="No draft versions yet"
                      description="Create a draft linked to a tracked branch or pull request to begin writing."
                      action={
                        <Button
                          variant="primary"
                          onClick={() => setCreateDraftOpen(true)}
                          disabled={!canAuthor}
                          title={!canAuthor ? "Author permissions are required" : undefined}
                        >
                          New Draft
                        </Button>
                      }
                    />
                  ) : versionQuery.isLoading ? (
                    <LoadingState label="Loading draft content..." />
                  ) : versionQuery.isError ? (
                    <ErrorState
                      message={describeError(versionQuery.error)}
                      onRetry={() => void versionQuery.refetch()}
                    />
                  ) : activeVersion && activeTab === "content" ? (
                    <div className="space-y-3">
                      <div className="flex flex-wrap items-center justify-between gap-2 rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] px-3 py-2 text-xs text-[var(--text-secondary)]">
                        <div className="flex flex-wrap items-center gap-3">
                          <span>
                            Version ID: <CopyableId value={activeVersion.versionId} />
                          </span>
                          {activeVersion.sourceTargetRef ? (
                            <span className="font-mono-meta">
                              {formatWorkflowLabel(activeVersion.sourceTargetKind)}: {activeVersion.sourceTargetRef}
                            </span>
                          ) : null}
                          {activeVersion.sourceSha ? (
                            <span className="inline-flex items-center gap-1">
                              Source SHA <CopyableId value={activeVersion.sourceSha} />
                            </span>
                          ) : null}
                        </div>
                        <span>Updated {formatDateTime(activeVersion.contentCreatedAt ?? activeVersion.createdAt)}</span>
                      </div>

                      {!isDraftEditable ? (
                        <Alert variant="info">
                          This version is currently{" "}
                          <strong>{formatWorkflowLabel(activeVersion.state)}</strong> and locked
                          for editing. Create a new draft or wait for review feedback to edit
                          again.
                        </Alert>
                      ) : null}

                      {hasServerUpdate && isDraftEditable && canAuthor ? (
                        <Alert variant="warning" className="items-center justify-between">
                          <span>
                            A newer version was saved on the server while you have unsaved edits.
                          </span>
                          <Button
                            type="button"
                            size="sm"
                            onClick={() => {
                              setEditorText(activeVersion.content ?? "");
                              setEditorDirty(false);
                              setHasServerUpdate(false);
                              setBanner(null);
                            }}
                          >
                            Discard &amp; reload server content
                          </Button>
                        </Alert>
                      ) : null}

                      <div className="space-y-1.5">
                        <div className="flex items-center justify-between">
                          <Label htmlFor="draft-editor-textarea">
                            {activeVersion.contentFormat === "TEXT" ? "Plain Text" : "Markdown Content"}
                          </Label>
                          <span
                            className={`font-mono-meta text-[11px] ${
                              contentTooLarge ? "text-[var(--danger-text)]" : "text-[var(--text-muted)]"
                            }`}
                          >
                            {contentBytes.toLocaleString()} / {MAX_DRAFT_CONTENT_BYTES.toLocaleString()} bytes
                          </span>
                        </div>
                        <Textarea
                          id="draft-editor-textarea"
                          rows={14}
                          className="font-mono text-xs leading-relaxed"
                          value={editorText}
                          readOnly={!isDraftEditable || !canAuthor}
                          onChange={(e) => {
                            setEditorText(e.target.value);
                            setEditorDirty(true);
                          }}
                        />
                      </div>

                      {isDraftEditable && canAuthor ? (
                        <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
                          <span className="text-xs text-[var(--text-muted)]">
                            {editorDirty
                              ? "Unsaved edits. Save before submitting for review."
                              : "All changes saved."}
                          </span>
                          <div className="flex items-center gap-2">
                            <Button
                              onClick={() => void saveContentMutation.mutate()}
                              disabled={
                                saveContentMutation.isPending ||
                                !activeEtag ||
                                contentBlank ||
                                contentTooLarge
                              }
                            >
                              <Save className="h-3.5 w-3.5" aria-hidden="true" />
                              {saveContentMutation.isPending ? "Saving..." : "Save Draft"}
                            </Button>
                            <Button
                              variant="primary"
                              onClick={() => setSubmitDialogOpen(true)}
                              disabled={
                                saveContentMutation.isPending ||
                                editorDirty ||
                                !activeEtag
                              }
                            >
                              <Send className="h-3.5 w-3.5" aria-hidden="true" />
                              Submit for Review
                            </Button>
                          </div>
                        </div>
                      ) : null}
                    </div>
                  ) : activeVersion && activeTab === "evidence" ? (
                    evidenceQuery.isLoading ? (
                      <LoadingState label="Loading persisted evidence..." />
                    ) : evidenceQuery.isError ? (
                      <ErrorState
                        message={describeError(evidenceQuery.error)}
                        onRetry={() => void evidenceQuery.refetch()}
                      />
                    ) : evidenceQuery.data ? (
                      <div className="space-y-4">
                        {evidenceQuery.data.sourceBinding ? (
                          <div className="grid gap-2 rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-3 text-xs sm:grid-cols-3">
                            <div>
                              <span className="text-[var(--text-muted)]">Target</span>
                              <p className="font-mono-meta mt-0.5 text-[var(--text-primary)]">
                                {evidenceQuery.data.sourceBinding.targetKind
                                  ? formatWorkflowLabel(evidenceQuery.data.sourceBinding.targetKind)
                                  : "—"}{" "}
                                {evidenceQuery.data.sourceBinding.targetRef ?? ""}
                              </p>
                            </div>
                            <div>
                              <span className="text-[var(--text-muted)]">Head SHA</span>
                              <div className="mt-0.5">
                                {evidenceQuery.data.sourceBinding.headSha ? (
                                  <CopyableId value={evidenceQuery.data.sourceBinding.headSha} />
                                ) : (
                                  "—"
                                )}
                              </div>
                            </div>
                            <div>
                              <span className="text-[var(--text-muted)]">Captured</span>
                              <p className="mt-0.5 text-[var(--text-primary)]">
                                {formatDateTime(evidenceQuery.data.sourceBinding.capturedAt)}
                              </p>
                            </div>
                          </div>
                        ) : null}

                        {evidenceQuery.data.evidence.length === 0 ? (
                          <EmptyState
                            title="No evidence items attached"
                            description="Persisted source verification records will appear here once captured."
                          />
                        ) : (
                          <Table>
                            <TableHeader>
                              <TableRow>
                                <TableHead>Kind</TableHead>
                                <TableHead>Reference</TableHead>
                                <TableHead>Source Ref</TableHead>
                                <TableHead>Attached</TableHead>
                              </TableRow>
                            </TableHeader>
                            <TableBody>
                              {evidenceQuery.data.evidence.map((ev) => (
                                <TableRow key={ev.ref}>
                                  <TableCell>
                                    <Lozenge tone="neutral">{formatWorkflowLabel(ev.kind)}</Lozenge>
                                  </TableCell>
                                  <TableCell>
                                    <CopyableId value={ev.ref} />
                                  </TableCell>
                                  <TableCell className="font-mono-meta text-xs text-[var(--text-secondary)]">
                                    {ev.sourceRef ?? ev.artifactRef ?? "—"}
                                  </TableCell>
                                  <TableCell className="text-xs text-[var(--text-secondary)]">
                                    {formatDateTime(ev.attachedAt)}
                                  </TableCell>
                                </TableRow>
                              ))}
                            </TableBody>
                          </Table>
                        )}
                      </div>
                    ) : null
                  ) : null}
                </CardContent>
              </Card>
            </>
          ) : null}
        </div>
      </div>
      </>
      )}

      <CreateDocumentDialog
        open={createDocOpen}
        workspaceId={workspaceId}
        repositoryIds={verifiedRepositoryIds}
        repositoryLabels={repoLabels}
        onClose={() => setCreateDocOpen(false)}
        onCreated={(created) => {
          setSelectedDocumentId(created.documentId);
          setSelectedVersionId("");
          setBanner({ variant: "success", text: `Created document "${created.title}".` });
        }}
      />

      {selectedDocumentId ? (
        <CreateDraftDialog
          open={createDraftOpen}
          documentId={selectedDocumentId}
          onClose={() => setCreateDraftOpen(false)}
          onCreated={async (draft) => {
            setBanner({
              variant: "success",
              text: `Created draft v${draft.versionNo}.`,
            });
            await Promise.all([
              queryClient.invalidateQueries({
                queryKey: queryKeys.documentDetail(selectedDocumentId),
              }),
              queryClient.invalidateQueries({
                queryKey: queryKeys.documentVersions(selectedDocumentId),
              }),
            ]);
            setSelectedVersionId(draft.versionId);
          }}
        />
      ) : null}

      <Dialog
        open={submitDialogOpen}
        onClose={() => setSubmitDialogOpen(false)}
        title="Submit for Staff Review"
        description="Lock this draft version and move it into the reviewer queue."
      >
        <form
          onSubmit={submitForm.handleSubmit((values) => submitMutation.mutate(values))}
          className="space-y-4"
          noValidate
        >
          {submitMutation.isError ? (
            <Alert variant="danger">{describeError(submitMutation.error)}</Alert>
          ) : null}

          <div className="space-y-1.5">
            <Label htmlFor="submit-review-note">Note for Reviewer (optional)</Label>
            <Textarea
              id="submit-review-note"
              rows={3}
              placeholder="Summarize what changed or what reviewers should verify..."
              {...submitForm.register("note")}
            />
            {submitForm.formState.errors.note ? (
              <p className="text-xs text-[var(--danger-text)]">
                {submitForm.formState.errors.note.message}
              </p>
            ) : null}
          </div>

          <div className="flex items-center justify-end gap-2">
            <Button
              type="button"
              onClick={() => setSubmitDialogOpen(false)}
              disabled={submitMutation.isPending}
            >
              Cancel
            </Button>
            <Button type="submit" variant="primary" disabled={submitMutation.isPending}>
              {submitMutation.isPending ? "Submitting..." : "Confirm Submit"}
            </Button>
          </div>
        </form>
      </Dialog>
    </div>
  );
}
