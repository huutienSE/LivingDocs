package com.livingdocs.analysis.repository;

import com.livingdocs.analysis.model.RepositoryEventAuthority;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.WorkerScopeRequest;
import com.livingdocs.analysis.security.S03TenantContext;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AnalysisWorkerStore {
    private final JdbcTemplate jdbc;
    private final S03TenantContext tenants;

    public Optional<Claim> claim(int leaseSeconds, int maxAttempts) {
        ClaimedId claimed = jdbc.query("SELECT * FROM intelligence.claim_repository_analysis_job(?, ?)",
                rs -> rs.next() ? new ClaimedId(rs.getObject("tenant_id", UUID.class),
                        rs.getObject("job_id", UUID.class), rs.getString("attempt_id")) : null,
                leaseSeconds, maxAttempts);
        if (claimed == null) return Optional.empty();
        return tenants.readInTenant(claimed.tenantId(), () -> jdbc.query("""
                SELECT j.job_id, j.tenant_id, j.workspace_id, j.repository_connection_id, j.external_job_key,
                       j.target_kind, j.target_ref, j.comparison_before_sha, j.authoritative_target_sha,
                       j.config_revision, j.lease_expires_at, j.worker_attempt_count, r.correlation_id,
                       j.event_authority #>> '{scope,bindingRevision}' AS binding,
                       j.event_authority #>> '{scope,policyRevision}' AS policy,
                       j.event_authority #>> '{source,targetGeneration}' AS generation,
                       j.event_authority #>> '{scope,repository,providerRepositoryId}' AS provider_repo,
                       j.event_authority #>> '{source,pullRequest,headRepository,providerRepositoryId}' AS head_repo,
                       j.event_authority #>> '{source,pullRequest,baseRef}' AS pr_base_ref
                  FROM intelligence.analysis_jobs j
                  JOIN LATERAL (
                      SELECT i.correlation_id FROM intelligence.repository_event_inbox i
                      WHERE i.tenant_id = j.tenant_id AND i.job_id = j.job_id ORDER BY i.admitted_at, i.event_id LIMIT 1
                  ) r ON true
                 WHERE j.tenant_id = ? AND j.job_id = ? AND j.current_attempt_id = ?
                   AND j.status = 'CLAIMED' AND j.lease_expires_at > clock_timestamp()
                """, rs -> {
            if (!rs.next()) return Optional.empty();
            String provider = rs.getString("provider_repo");
            String prBaseRef = rs.getString("pr_base_ref");
            String base = rs.getString("comparison_before_sha");
            var authority = new RepositoryEventAuthority(rs.getLong("binding"), rs.getLong("policy"),
                    rs.getLong("generation"), provider, Optional.ofNullable(rs.getString("head_repo")).orElse(provider),
                    prBaseRef, prBaseRef == null ? null : base, null);
            return Optional.of(new Claim(claimed.jobId(), claimed.tenantId(), rs.getObject("workspace_id", UUID.class),
                    rs.getObject("repository_connection_id", UUID.class), rs.getString("external_job_key"),
                    rs.getString("target_kind"), rs.getString("target_ref"), base,
                    rs.getString("authoritative_target_sha"), rs.getString("config_revision"), claimed.attemptId(),
                    rs.getTimestamp("lease_expires_at").toInstant(), rs.getInt("worker_attempt_count"),
                    rs.getObject("correlation_id", UUID.class), authority));
        }, claimed.tenantId(), claimed.jobId(), claimed.attemptId()));
    }

    public boolean active(WorkerScopeRequest request) {
        return tenants.readInTenant(request.tenantId(), () -> Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM intelligence.analysis_jobs
                    WHERE tenant_id = ? AND workspace_id = ? AND repository_connection_id = ?
                      AND job_id = ? AND external_job_key = ? AND current_attempt_id = ?
                      AND status = 'CLAIMED' AND event_authority IS NOT NULL
                      AND lease_expires_at > clock_timestamp()
                )
                """, Boolean.class, request.tenantId(), request.workspaceId(), request.repositoryConnectionId(),
                request.jobId(), request.externalJobKey(), request.attemptId())));
    }

    public boolean pinConfig(Claim claim, String config) {
        return tenants.writeInTenant(claim.tenantId(), () -> jdbc.update("""
                UPDATE intelligence.analysis_jobs
                SET config_revision = ?, row_version = row_version + 1, updated_at = clock_timestamp()
                WHERE tenant_id = ? AND job_id = ? AND current_attempt_id = ? AND status = 'CLAIMED'
                  AND lease_expires_at > clock_timestamp() AND (config_revision IS NULL OR config_revision = ?)
                """, config, claim.tenantId(), claim.jobId(), claim.attemptId(), config) == 1);
    }

    public void finish(Claim claim, Disposition disposition, String diagnostic, int retrySeconds) {
        tenants.writeInTenant(claim.tenantId(), () -> jdbc.update("""
                UPDATE intelligence.analysis_jobs j
                  SET status = ?, result_disposition = ?, processing_status = ?,
                      overall_outcome = 'INCONCLUSIVE', evidence_status = ?,
                      safe_diagnostics = jsonb_build_array(jsonb_build_object('reasonCode', ?::text)),
                      worker_next_attempt_at = CASE WHEN ? > 0 THEN clock_timestamp() + make_interval(secs => ?) END,
                      updated_at = clock_timestamp(), row_version = row_version + 1
                WHERE j.tenant_id = ? AND j.job_id = ? AND j.current_attempt_id = ?
                  AND j.status IN ('CLAIMED', 'RETRY_PENDING') AND j.lease_expires_at > clock_timestamp()
                """, disposition.status, disposition.result, disposition.processing, disposition.evidence,
                diagnostic, retrySeconds, retrySeconds, claim.tenantId(), claim.jobId(), claim.attemptId()));
    }

    private record ClaimedId(UUID tenantId, UUID jobId, String attemptId) {}

    public record Claim(UUID jobId, UUID tenantId, UUID workspaceId, UUID repositoryId, String externalKey,
                        String targetKind, String targetRef, String baseSha, String headSha, String config,
                        String attemptId, Instant leaseExpiresAt, int attemptCount, UUID correlationId,
                        RepositoryEventAuthority authority) {}

    public enum Disposition {
        RETRY("RETRY_PENDING", "DEFERRED_UNKNOWN_CURRENTNESS", "PARTIAL", "PARTIAL"),
        FAILED("FAILED", "TERMINAL_FAILED", "FAILED", "REJECTED"),
        STALE("SUPPRESSED", "SUPPRESSED_STALE", "OUT_OF_SCOPE", "REJECTED"),
        INITIAL("COMPLETED", "APPLIED_CURRENT", "PARTIAL", "PARTIAL");

        private final String status;
        private final String result;
        private final String processing;
        private final String evidence;

        Disposition(String status, String result, String processing, String evidence) {
            this.status = status;
            this.result = result;
            this.processing = processing;
            this.evidence = evidence;
        }
    }
}
