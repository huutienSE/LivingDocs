import { useState } from "react";
import { useParams } from "react-router-dom";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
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
import { PlatformPageHeading } from "./PlatformAdminContent";

const CONFIG_SECTIONS = {
  auth: {
    title: "Auth & Integrations",
    description: "Platform defaults for OAuth identity providers and GitHub App integration boundaries.",
    fields: [
      { label: "Password Policy", value: "12–64 characters (max 72 UTF-8 bytes)" },
      { label: "Session Lifetime", value: "15 minutes access token / rotating refresh cookie" },
      { label: "GitHub App Callback Path", value: "Verified domain callback enabled" },
      { label: "Google OpenID Connect", value: "Environment feature-flagged" },
    ],
  },
  triggers: {
    title: "Trigger & Analysis",
    description: "Webhook ingestion bounds, concurrency limits, and analysis execution safeguards.",
    fields: [
      { label: "Default Branch Matching", value: "Tracked branches & pull request heads" },
      { label: "Max Concurrent Jobs per Repo", value: "4 parallel workers" },
      { label: "Retry Policy", value: "Exponential backoff up to 3 attempts" },
      { label: "Stale Run Suppression", value: "Auto-supersede outdated commits on push" },
    ],
  },
  ai: {
    title: "AI & Retrieval",
    description: "Model runtime endpoints, context retrieval bounds, and draft suggestion thresholds.",
    fields: [
      { label: "Retrieval Scope", value: "Strictly workspace & verified repo isolated" },
      { label: "Draft Materialization", value: "Requires verified source head and attribution" },
      { label: "Token Budget Limit", value: "Bounded context window per execution" },
      { label: "Human Review Enforcement", value: "Always required prior to publishing" },
    ],
  },
  retention: {
    title: "Retention & Alerts",
    description: "Platform audit retention window, evidence archival policies, and operational alerts.",
    fields: [
      { label: "Audit Event Retention", value: "365 days immutable storage" },
      { label: "Analysis Evidence Retention", value: "90 days per completed run" },
      { label: "Max Query Window", value: "90 days per audit export" },
      { label: "Dead-Letter Notification", value: "Routed to operational health board" },
    ],
  },
} as const;

/**
 * Planned Platform Configuration view displaying read-only governance defaults until backend
 * configuration catalog contracts are finalized.
 */
export function PlatformConfigurationPage() {
  const { section = "auth" } = useParams<{ section: string }>();
  const config =
    CONFIG_SECTIONS[section as keyof typeof CONFIG_SECTIONS] ?? CONFIG_SECTIONS.auth;

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5">
        <PlatformPageHeading title={config.title} description={config.description} />
        <Lozenge>Planned</Lozenge>
      </div>

      <Alert variant="info">
        Configuration settings are shown in read-only preview mode until platform configuration management endpoints are activated.
      </Alert>

      <Card className="p-5">
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          {config.fields.map((field) => (
            <div key={field.label} className="space-y-1">
              <Label>{field.label}</Label>
              <Input value={field.value} readOnly />
            </div>
          ))}
        </div>
      </Card>
    </div>
  );
}

const SAMPLE_OPERATIONS_JOBS = [
  { jobId: "op-sync-8102", kind: "Repository Snapshot Sync", scope: "All active orgs", status: "COMPLETED", updated: "3m ago" },
  { jobId: "op-audit-8101", kind: "Audit Rollup Window", scope: "Platform security", status: "RUNNING", updated: "Just now" },
  { jobId: "op-index-8099", kind: "Knowledge Index Refresh", scope: "Core workspaces", status: "FAILED", updated: "1h ago" },
] as const;

/**
 * Planned Platform Processing Jobs view for operational backlog visibility.
 */
export function PlatformOperationsJobsPage() {
  const [filter, setFilter] = useState<"ALL" | "RUNNING" | "COMPLETED" | "FAILED">("ALL");
  const visible = SAMPLE_OPERATIONS_JOBS.filter(
    (item) => filter === "ALL" || item.status === filter,
  );

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5">
        <PlatformPageHeading
          title="Processing Jobs"
          description="Monitor background ingestion, indexing, and scheduled platform jobs."
        />
        <Lozenge>Planned</Lozenge>
      </div>

      <Alert variant="info">
        Live cross-organization job telemetry is awaiting activation. Current layout shows the operational queue structure.
      </Alert>

      <div className="flex flex-wrap gap-1.5">
        {(["ALL", "RUNNING", "COMPLETED", "FAILED"] as const).map((status) => (
          <button
            key={status}
            type="button"
            onClick={() => setFilter(status)}
            className={cn(
              "h-7 rounded-[4px] border px-2.5 text-xs font-medium",
              filter === status
                ? "border-[var(--accent-border)] bg-[var(--bg-selected)] font-semibold text-[var(--accent-hover)]"
                : "border-[var(--border-default)] bg-[var(--bg-surface)] text-[var(--text-secondary)] hover:bg-[var(--bg-hover)]",
            )}
          >
            {status === "ALL" ? "All" : status === "RUNNING" ? "Running" : status === "COMPLETED" ? "Completed" : "Failed"}
          </button>
        ))}
      </div>

      <div className="overflow-x-auto">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Job ID</TableHead>
              <TableHead>Workload</TableHead>
              <TableHead>Scope</TableHead>
              <TableHead>Status</TableHead>
              <TableHead>Updated</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {visible.map((job) => (
              <TableRow key={job.jobId}>
                <TableCell className="font-mono-meta">{job.jobId}</TableCell>
                <TableCell className="font-medium">{job.kind}</TableCell>
                <TableCell>{job.scope}</TableCell>
                <TableCell>
                  <Lozenge
                    tone={
                      job.status === "COMPLETED"
                        ? "success"
                        : job.status === "RUNNING"
                          ? "accent"
                          : "danger"
                    }
                  >
                    {job.status}
                  </Lozenge>
                </TableCell>
                <TableCell className="text-xs text-[var(--text-secondary)]">{job.updated}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </div>
    </div>
  );
}

const HEALTH_SERVICES = [
  { name: "Identity & Access", role: "Authentication, tenants, RBAC", state: "Healthy" },
  { name: "Repository Integration", role: "GitHub OAuth, webhooks, source sync", state: "Healthy" },
  { name: "Source Intelligence", role: "Diff analysis, drift issues, code map", state: "Healthy" },
  { name: "Document Governance", role: "Draft authoring, review & approval", state: "Healthy" },
  { name: "AI Retrieval", role: "Context grounding & draft assistance", state: "Standby" },
  { name: "API Gateway", role: "Edge routing & token enforcement", state: "Healthy" },
] as const;

/**
 * Planned Platform System Health view summarizing platform component readiness.
 */
export function PlatformOperationsHealthPage() {
  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5">
        <PlatformPageHeading
          title="System Health"
          description="Operational readiness of LivingDocs platform services and edge routing."
        />
        <Lozenge>Planned</Lozenge>
      </div>

      <Alert variant="info">
        Aggregated platform telemetry feeds are awaiting backend health stream integration.
      </Alert>

      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-3">
        {HEALTH_SERVICES.map((svc) => (
          <Card key={svc.name} className="space-y-2.5 p-5">
            <div className="flex items-center justify-between gap-2">
              <strong className="text-sm text-[var(--text-primary)]">{svc.name}</strong>
              <Lozenge tone={svc.state === "Healthy" ? "success" : "neutral"}>{svc.state}</Lozenge>
            </div>
            <p className="text-xs text-[var(--text-secondary)]">{svc.role}</p>
          </Card>
        ))}
      </div>
    </div>
  );
}
